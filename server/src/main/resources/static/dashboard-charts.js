/*
 * Shared Chart.js helpers for the dashboard pages (query-total, metric-detail).
 * Centralises the Datadog-style x-axis tick reduction (fixed interval, aligned
 * to real clock-time boundaries rather than bucket index) and the tooltip
 * styling (solid background, larger font) so both pages stay consistent.
 */
window.DashboardCharts = (function () {

  function themeColors() {
    const styles = getComputedStyle(document.documentElement);
    return {
      background: styles.getPropertyValue('--pico-background-color').trim() || '#ffffff',
      codeBackground: styles.getPropertyValue('--pico-code-background-color').trim() || '#1a1a1a',
      grid: styles.getPropertyValue('--pico-muted-border-color').trim() || 'rgba(127, 127, 127, 0.25)',
      text: styles.getPropertyValue('--pico-color').trim() || '#373c44'
    };
  }

  function applyTheme() {
    if (typeof Chart === 'undefined') {
      return;
    }
    const colors = themeColors();
    Chart.defaults.color = colors.text;
    Chart.defaults.borderColor = colors.grid;
  }

  // Bucket labels are pre-formatted server-side as fixed-width "MM-dd HH:mm"
  // (see BUCKET_LABEL_FORMAT in the UI controllers), so the time-only portion
  // is always the last 5 characters.
  function timeOnly(label) {
    return label.slice(-5);
  }

  function timeZone() {
    const select = document.getElementById('time-zone-select');
    if (select) {
      return select.value === 'utc' ? 'UTC' : undefined;
    }

    return new URL(window.location.href).searchParams.get('tz') === 'utc' ? 'UTC' : undefined;
  }

  function selectionRangeText(from, to) {
    const options = {timeZone: timeZone()};
    return new Date(from).toLocaleString(undefined, options) + ' - ' + new Date(to).toLocaleString(undefined, options);
  }

  const timeZoneSelect = document.getElementById('time-zone-select');
  if (timeZoneSelect) {
    timeZoneSelect.value = new URL(window.location.href).searchParams.get('tz') === 'utc'
      ? 'utc' : 'browser';
  }

  function localize(data) {
    if (!data || !data.timestamps || data.timestamps.length !== data.labels.length) {
      return data;
    }
    const zone = timeZone();
    const formatter = new Intl.DateTimeFormat('en-US', {
      timeZone: zone,
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23'
    });
    data.labels = data.timestamps.map(function (timestamp) {
      const parts = Object.fromEntries(formatter.formatToParts(new Date(timestamp))
        .map(function (part) { return [part.type, part.value]; }));
      return parts.month + '-' + parts.day + ' ' + parts.hour + ':' + parts.minute;
    });
    return data;
  }

  function emptyDataForRange(data, range) {
    if (!range) {
      return data;
    }
    const from = Number(range.from);
    const to = Number(range.to);
    if (!Number.isFinite(from) || !Number.isFinite(to) || from >= to) {
      return data;
    }
    const preferredBucketMinutes = Math.max(1, Number(data.bucketMinutes) || 1);
    const rangeMinutes = (to - from) / 60000;
    const bucketMinutes = Math.max(preferredBucketMinutes, Math.ceil(rangeMinutes / 180));
    const bucketMillis = bucketMinutes * 60000;
    const timestamps = [];
    for (let timestamp = (Math.floor(from / bucketMillis) + 1) * bucketMillis; timestamp < to;
         timestamp += bucketMillis) {
      timestamps.push(timestamp);
    }
    timestamps.push(to);
    return {
      labels: timestamps.map(function (timestamp) { return new Date(timestamp).toISOString(); }),
      timestamps: timestamps,
      datasets: [],
      bucketMinutes: bucketMinutes
    };
  }

  function countsPerMinute(values, coveredMinutes) {
    return values.map(function (value, index) {
      return value !== null && coveredMinutes[index] > 0 ? value / coveredMinutes[index] : null;
    });
  }

  function timerRateChart(data) {
    const datasets = data.datasets.map(dataset => ({
      ...dataset,
      data: dataset.data.map((micros, i) =>
        micros !== null && data.coveredMinutes[i] > 0 ? micros / (1000 * data.coveredMinutes[i]) : null)
    }));
    return localize({...data, datasets});
  }

  function minutesOfDay(label) {
    const [hh, mm] = timeOnly(label).split(':');
    return Number(hh) * 60 + Number(mm);
  }

  // A small, fixed number of evenly-spaced tick labels rather than one label
  // per bucket. Interval widens with the selected range (e.g. every 15min for
  // a 1h window, every 30min for up to 6h, etc.).
  function pickIntervalMinutes(totalMinutes) {
    const steps = [[60, 15], [360, 30], [720, 60], [1440, 120], [2880, 360], [10080, 1440]];
    for (const [maxMinutes, interval] of steps) {
      if (totalMinutes <= maxMinutes) {
        return interval;
      }
    }
    return 1440;
  }

  function durationUnitFor(maxMs) {
    if (maxMs < 1000) {
      return 'ms';
    }
    if (maxMs < 60000) {
      return 's';
    }
    if (maxMs < 3600000) {
      return 'min';
    }
    return 'h';
  }

  function compactDuration(value, unit) {
    return durationValue(value, unit) + ' ' + unit;
  }

  function rankingMillis(value) {
    const absolute = Math.abs(value);
    if (absolute >= 1000000) {
      return Number((value / 1000000).toFixed(1)) + 'm';
    }
    if (absolute >= 1000) {
      return Number((value / 1000).toFixed(1)) + 'k';
    }
    return String(Number(value.toFixed(3)));
  }

  function durationValue(value, unit) {
    const divisor = unit === 's' ? 1000 : unit === 'min' ? 60000 : unit === 'h' ? 3600000 : 1;
    const scaled = value / divisor;
    const magnitude = Math.abs(scaled);
    const decimalPlaces = magnitude === 0 || magnitude >= 1
      ? 1
      : Math.min(8, Math.ceil(-Math.log10(magnitude)) + 1);
    return String(Number(scaled.toFixed(decimalPlaces)));
  }

  function detailedDuration(value) {
    if (value < 1000) {
      return compactDuration(value, 'ms');
    }
    if (value < 60000) {
      return compactDuration(value, 's');
    }
    if (value < 3600000) {
      return Math.floor(value / 60000) + 'm ' + Math.round((value % 60000) / 1000) + 's';
    }
    return Math.floor(value / 3600000) + 'h '
      + Math.floor((value % 3600000) / 60000) + 'm';
  }

  /**
   * Builds a Chart.js category-scale x-axis config: un-rotated, time-only
   * (date included only once the range spans multiple days) tick labels
   * aligned to real clock-time boundaries (e.g. :00/:15/:30/:45) rather than
   * an arbitrary offset from the window's start.
   */
  function buildXScale(labels, bucketMinutes, maxTicksLimit) {
    const totalRangeMinutes = labels.length * (bucketMinutes || 1);
    const tickIntervalMinutes = pickIntervalMinutes(totalRangeMinutes);
    const compactWindow = maxTicksLimit !== undefined && totalRangeMinutes >= 2880;
    const autoSkip = totalRangeMinutes > 10080 || compactWindow;
    const showDate = totalRangeMinutes > 1440;
    return {
      afterBuildTicks: function (scale) {
        scale.ticks = scale.ticks.filter(function (tick) {
          const label = labels[tick.value];
          if (label === undefined) {
            return false;
          }
          if (tickIntervalMinutes === 1440) {
            return tick.value === 0 || label.slice(0, 5) !== labels[tick.value - 1].slice(0, 5);
          }
          return minutesOfDay(label) % tickIntervalMinutes === 0;
        });
      },
      grid: {
        color: themeColors().grid
      },
      ticks: {
        autoSkip: autoSkip,
        maxTicksLimit: compactWindow ? maxTicksLimit : 8,
        maxRotation: 0,
        minRotation: 0,
        color: themeColors().text,
        callback: function (value) {
          const label = labels[value];
          return showDate ? label : timeOnly(label);
        }
      }
    };
  }

  /** Solid (non-transparent), ~20% larger-font tooltip styling shared by all charts. */
  function tooltipOptions(labels, extraCallbacks) {
    const colors = themeColors();
    return {
      backgroundColor: colors.codeBackground,
      titleColor: colors.text,
      bodyColor: colors.text,
      footerColor: colors.text,
      titleFont: {size: 17},
      bodyFont: {size: 14},
      footerFont: {size: 14},
      padding: 10,
      caretPadding: 12,
      callbacks: Object.assign({
        title: function (items) {
          return items.length ? labels[items[0].dataIndex] : '';
        }
      }, extraCallbacks || {})
    };
  }

  function hideHtmlTooltip(tooltipId) {
    const container = document.getElementById(tooltipId);
    if (!container) {
      return;
    }
    container.classList.remove('is-visible');
    container.setAttribute('aria-hidden', 'true');
  }

  function htmlTooltip(labels, tooltipId, content) {
    return Object.assign(tooltipOptions(labels), {
      enabled: false,
      external: function (context) {
        const container = document.getElementById(tooltipId);
        const tooltip = context.tooltip;
        if (!container) {
          return;
        }
        if (tooltip.opacity === 0 || tooltip.dataPoints.length === 0) {
          hideHtmlTooltip(tooltipId);
          return;
        }

        const details = content(tooltip.dataPoints[0]);
        container.replaceChildren();

        const contextPanel = document.createElement('div');
        contextPanel.className = 'chart-tooltip-context';
        const time = document.createElement('span');
        time.className = 'chart-tooltip-time';
        time.textContent = tooltip.title && tooltip.title.length ? tooltip.title[0] : '';
        contextPanel.appendChild(time);
        const label = document.createElement('span');
        label.className = 'chart-tooltip-label';
        label.textContent = details.label;
        contextPanel.appendChild(label);
        container.appendChild(contextPanel);

        const measurement = document.createElement('div');
        measurement.className = 'chart-tooltip-measurement';
        const metric = document.createElement('span');
        metric.className = 'chart-tooltip-metric';
        metric.textContent = details.metric;
        measurement.appendChild(metric);
        const value = document.createElement('span');
        value.className = 'chart-tooltip-value';
        value.textContent = details.value;
        measurement.appendChild(value);
        container.appendChild(measurement);

        container.classList.add('is-visible');
        container.setAttribute('aria-hidden', 'false');
        const parent = container.parentElement;
        const maxLeft = Math.max(parent.clientWidth - container.offsetWidth, 0);
        const left = Math.min(Math.max(tooltip.caretX + 12, 0), maxLeft);
        const top = tooltip.caretY - container.offsetHeight - 12;
        container.style.left = left + 'px';
        container.style.top = top + 'px';
      }
    });
  }

  let sharedCrosshairTimestamp = null;

  function redrawSharedCrosshairs(source) {
    Object.values(Chart.instances).forEach(function (chart) {
      if (chart !== source && chart.options.plugins && chart.options.plugins.sharedCrosshair) {
        chart.draw();
      }
    });
  }

  function setSharedCrosshairTimestamp(timestamp, source) {
    if (sharedCrosshairTimestamp === timestamp) {
      return;
    }
    sharedCrosshairTimestamp = timestamp;
    redrawSharedCrosshairs(source);
  }

  const sharedCrosshair = {
    id: 'sharedCrosshair',
    afterEvent: function (chart, args) {
      const options = chart.options.plugins && chart.options.plugins.sharedCrosshair;
      if (!options) {
        return;
      }
      if (args.event.type === 'mouseout') {
        setSharedCrosshairTimestamp(null, chart);
        args.changed = true;
        return;
      }
      if (args.event.type !== 'mousemove' && args.event.type !== 'touchmove') {
        return;
      }
      const active = chart.getActiveElements();
      const timestamps = Array.from(options.timestamps || []);
      const timestamp = active.length ? timestamps[active[0].index] : null;
      setSharedCrosshairTimestamp(timestamp || null, chart);
      args.changed = true;
    },
    afterDraw: function (chart, _, options) {
      if (sharedCrosshairTimestamp === null || !chart.scales.x || !chart.chartArea) {
        return;
      }
      const timestamps = Array.from(options.timestamps || []);
      const index = timestamps.indexOf(sharedCrosshairTimestamp);
      if (index < 0) {
        return;
      }
      const x = chart.scales.x.getPixelForValue(index);
      if (x < chart.chartArea.left || x > chart.chartArea.right) {
        return;
      }
      const context = chart.ctx;
      context.save();
      context.globalAlpha = 0.6;
      context.strokeStyle = themeColors().text;
      context.lineWidth = 2;
      context.beginPath();
      context.moveTo(x, chart.chartArea.top);
      context.lineTo(x, chart.chartArea.bottom);
      context.stroke();
      context.restore();
    }
  };

  const rangeSelection = {
    id: 'rangeSelection',
    beforeDatasetsDraw: function (chart, _, options) {
      if (!options || options.start === undefined || options.end === undefined
        || !chart.scales.x || !chart.chartArea) {
        return;
      }
      const start = chart.scales.x.getPixelForValue(options.start);
      const end = chart.scales.x.getPixelForValue(options.end);
      const step = options.end > options.start
        ? (end - start) / (options.end - options.start)
        : chart.chartArea.width / Math.max(1, chart.data.labels.length);
      const left = Math.max(chart.chartArea.left, Math.min(start, end) - step / 2);
      const right = Math.min(chart.chartArea.right, Math.max(start, end) + step / 2);
      const context = chart.ctx;
      context.save();
      context.fillStyle = 'rgba(40, 80, 120, 0.12)';
      context.fillRect(left, chart.chartArea.top, right - left, chart.chartArea.height);
      context.restore();
    }
  };

  function crosshair(data) {
    return {timestamps: data.timestamps || []};
  }

  function appendSeriesLegendLabel(button, label) {
    const text = document.createElement('span');
    text.className = 'legend-label';
    text.textContent = label;
    button.appendChild(text);
  }

  function renderSeriesLegendLabelToggle(container) {
    if (!container) {
      return;
    }
    const stateParam = container.dataset.labelState;
    const existing = container.querySelector('.legend-label-toggle');
    if (existing) {
      existing.remove();
    }
    container.classList.remove('legend-label-toggle-enabled');
    if (!stateParam || !container.querySelector('.legend-series-toggle')) {
      container.classList.remove('legend-labels-visible');
      return;
    }

    container.classList.add('legend-label-toggle-enabled');
    let labelsVisible = new URLSearchParams(window.location.search).get(stateParam) === 'labels';
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'legend-label-toggle';
    button.setAttribute('aria-pressed', String(labelsVisible));
    const icon = document.createElement('span');
    icon.className = 'legend-label-icon';
    icon.setAttribute('aria-hidden', 'true');
    icon.textContent = 'A';
    button.appendChild(icon);

    const update = function () {
      container.classList.toggle('legend-labels-visible', labelsVisible);
      button.setAttribute('aria-pressed', String(labelsVisible));
      const action = labelsVisible ? 'Hide' : 'Show';
      button.setAttribute('aria-label', action + ' series names');
      button.title = action + ' series names';
    };
    button.addEventListener('click', function () {
      labelsVisible = !labelsVisible;
      update();
      const url = new URL(window.location.href);
      if (labelsVisible) {
        url.searchParams.set(stateParam, 'labels');
      } else {
        url.searchParams.delete(stateParam);
      }
      window.history.replaceState(null, '', url.pathname + url.search + url.hash);
    });
    container.insertBefore(button, container.firstChild);
    update();
  }

  function renderSeriesLegend(container, chart, selection) {
    if (!container || !chart) {
      return;
    }
    container.replaceChildren();
    if (selection) {
      let changed = false;
      chart.data.datasets.forEach(function (dataset, index) {
        const visible = selection.solo === null ? !selection.hidden.has(dataset.label) : selection.solo === dataset.label;
        if (chart.isDatasetVisible(index) !== visible) {
          chart.setDatasetVisibility(index, visible);
          changed = true;
        }
      });
      if (changed) {
        chart.update('none');
      }
    }
    const updateButtons = function () {
      container.querySelectorAll('.legend-series-toggle').forEach(function (button) {
        button.setAttribute('aria-pressed', String(chart.isDatasetVisible(Number(button.dataset.index))));
      });
    };
    chart.data.datasets.forEach(function (dataset, index) {
      const button = document.createElement('button');
      button.type = 'button';
      button.className = 'legend-series-toggle';
      button.title = dataset.label;
      button.setAttribute('aria-label', 'Toggle ' + dataset.label);
      button.dataset.index = String(index);
      const swatch = document.createElement('span');
      swatch.className = 'legend-swatch';
      swatch.style.backgroundColor = dataset.backgroundColor;
      button.appendChild(swatch);
      appendSeriesLegendLabel(button, dataset.label);
      button.addEventListener('click', function (event) {
        if (event.ctrlKey || event.metaKey) {
          chart.setDatasetVisibility(index, !chart.isDatasetVisible(index));
          if (selection) {
            selection.solo = null;
            chart.data.datasets.forEach(function (item, i) {
              if (chart.isDatasetVisible(i)) {
                selection.hidden.delete(item.label);
              } else {
                selection.hidden.add(item.label);
              }
            });
          }
        } else {
          const onlyThisSeries = chart.data.datasets.every(function (_, datasetIndex) {
            return datasetIndex === index
              ? chart.isDatasetVisible(datasetIndex)
              : !chart.isDatasetVisible(datasetIndex);
          });
          if (selection) {
            selection.solo = onlyThisSeries ? null : dataset.label;
            selection.hidden.clear();
          }
          chart.data.datasets.forEach(function (_, datasetIndex) {
            chart.setDatasetVisibility(datasetIndex, onlyThisSeries || datasetIndex === index);
          });
        }
        chart.update('none');
        updateButtons();
      });
      container.appendChild(button);
    });
    updateButtons();
    renderSeriesLegendLabelToggle(container);
  }

  function selectionBounds(data, start, end) {
    const times = data.timestamps;
    const step = data.bucketMinutes * 60000;
    let from = start > 0 ? times[start - 1] : (Math.ceil(times[0] / step) - 1) * step;
    if (start === 0) {
      const params = new URLSearchParams(window.location.search);
      const customFrom = Date.parse(params.get('from'));
      const preset = /^(\d+)([mhd])$/.exec(params.get('range') || '4h');
      if (Number.isFinite(customFrom)) {
        from = Math.max(from, customFrom);
      } else if (preset) {
        const minutes = Number(preset[1]) * {m: 1, h: 60, d: 1440}[preset[2]];
        from = Math.max(from, times[times.length - 1] - minutes * 60000);
      }
    }
    return {from: new Date(from), to: new Date(times[end])};
  }

  function attachRangeSelection(canvas, chartSupplier, dataSupplier) {
    if (!canvas || canvas.dataset.rangeSelectionAttached === 'true') {
      return;
    }
    canvas.dataset.rangeSelectionAttached = 'true';
    canvas.style.touchAction = 'none';
    let dragging = false;
    let startIndex = null;

    function indexAt(event, chart, data) {
      if (!chart || !chart.scales.x || !chart.chartArea || !data.timestamps.length) {
        return null;
      }
      const position = Chart.helpers.getRelativePosition(event, chart);
      if (position.x < chart.chartArea.left || position.x > chart.chartArea.right
        || position.y < chart.chartArea.top || position.y > chart.chartArea.bottom) {
        return null;
      }
      return Math.max(0, Math.min(data.timestamps.length - 1,
        Math.round(chart.scales.x.getValueForPixel(position.x))));
    }

    function finish(event) {
      if (!dragging) {
        return;
      }
      const chart = chartSupplier();
      const data = dataSupplier();
      const endIndex = indexAt(event, chart, data);
      dragging = false;
      if (canvas.hasPointerCapture(event.pointerId)) {
        canvas.releasePointerCapture(event.pointerId);
      }
      if (endIndex === null || endIndex === startIndex) {
        setRangeSelection(chart, null, null);
        startIndex = null;
        return;
      }
      const start = Math.min(startIndex, endIndex);
      const end = Math.max(startIndex, endIndex);
      const bounds = selectionBounds(data, start, end);
      const current = new URLSearchParams(window.location.search);
      current.set('from', bounds.from.toISOString());
      current.set('to', bounds.to.toISOString());
      window.location.href = window.location.pathname + '?' + current.toString();
      startIndex = null;
    }

    canvas.addEventListener('pointerdown', function (event) {
      if (event.button !== 0) {
        return;
      }
      const chart = chartSupplier();
      const data = dataSupplier();
      const index = indexAt(event, chart, data);
      if (index === null) {
        return;
      }
      dragging = true;
      startIndex = index;
      setRangeSelection(chart, index, index);
      canvas.setPointerCapture(event.pointerId);
      event.preventDefault();
    });
    canvas.addEventListener('pointermove', function (event) {
      if (dragging) {
        const chart = chartSupplier();
        const data = dataSupplier();
        const index = indexAt(event, chart, data);
        if (index !== null) {
          setRangeSelection(chart, startIndex, index);
        }
        event.preventDefault();
      }
    });
    canvas.addEventListener('pointerup', finish);
    canvas.addEventListener('pointercancel', function (event) {
      if (dragging) {
        dragging = false;
        startIndex = null;
        setRangeSelection(chartSupplier(), null, null);
        if (canvas.hasPointerCapture(event.pointerId)) {
          canvas.releasePointerCapture(event.pointerId);
        }
      }
    });
  }

  function bindCustomRange(form) {
    const range = form?.elements.namedItem('range');
    if (range?.value !== 'custom') {
      return;
    }
    const params = new URLSearchParams(window.location.search);
    const bounds = ['from', 'to'].map(function (name) {
      const input = form.querySelector('#custom-range-' + name);
      const original = params.get(name);
      const date = new Date(original || '');
      if (Number.isFinite(date.getTime())) {
        input.value = new Date(date.getTime() - date.getTimezoneOffset() * 60000).toISOString().slice(0, 16);
      }
      const displayed = input.value;
      return function () {
        return input.value === displayed ? original : new Date(input.value).toISOString();
      };
    });
    form.querySelector('#custom-range-controls').hidden = false;
    form.addEventListener('submit', function (event) {
      form.querySelectorAll('.custom-range-bound').forEach(input => input.remove());
      if (range.value !== 'custom') {
        return;
      }
      if (!form.querySelector('#custom-range-from').value || !form.querySelector('#custom-range-to').value) {
        event.preventDefault();
        window.alert('Enter both a custom range start and end.');
        return;
      }
      const [from, to] = bounds.map(read => read());
      if (!(Date.parse(from) < Date.parse(to))) {
        event.preventDefault();
        window.alert('The custom range start must be before the end.');
        return;
      }
      for (const [name, value] of Object.entries({from, to})) {
        const input = document.createElement('input');
        input.type = 'hidden';
        input.className = 'custom-range-bound';
        input.name = name;
        input.value = value;
        form.appendChild(input);
      }
    });
  }

  function setRangeSelection(chart, start, end) {
    if (!chart) {
      return;
    }
    chart.options.plugins.rangeSelection = start === null ? null : {start, end};
    chart.update('none');
  }

  applyTheme();
  if (typeof Chart !== 'undefined') {
    Chart.register(sharedCrosshair);
    Chart.register(rangeSelection);
  }
  window.addEventListener('insight-theme-change', applyTheme);

  /** Sets a pointer cursor while hovering a clickable chart element. */
  function pointerOnHover(evt, elements) {
    if (evt.native && evt.native.target) {
      evt.native.target.style.cursor = elements.length ? 'pointer' : 'default';
    }
  }

  function isolatedPointRadius(context) {
    const data = context.dataset.data;
    const i = context.dataIndex;
    return data[i] != null && data[i - 1] == null && data[i + 1] == null ? 3 : 0;
  }

  return {
    isolatedPointRadius, timeOnly, minutesOfDay, pickIntervalMinutes, buildXScale, tooltipOptions, htmlTooltip,
    hideHtmlTooltip, localize, emptyDataForRange, countsPerMinute, timerRateChart,
    pointerOnHover, durationUnitFor, compactDuration, detailedDuration,
    durationValue, rankingMillis, attachRangeSelection, bindCustomRange, selectionBounds, selectionRangeText,
    themeColors, applyTheme, crosshair, setSharedCrosshairTimestamp, renderSeriesLegend,
    appendSeriesLegendLabel, renderSeriesLegendLabelToggle
  };
})();
