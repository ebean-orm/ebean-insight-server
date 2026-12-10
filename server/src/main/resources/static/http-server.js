(function () {
  const charts = [
    {id: 'http-5xx', dataKey: 'http5xx', rateKey: 'httpServer5xxRate'},
    {id: 'http-4xx', dataKey: 'http4xx', rateKey: 'http4xxRate'},
    {id: 'http-2xx', dataKey: 'http2xx', rateKey: 'http2xxRate'},
    {id: 'http-errors-by-route', dataKey: 'httpErrorsByRoute', legendId: 'http-errors-by-route-legend'}
  ];

  if (typeof Chart === 'undefined' || !window.DashboardCharts) {
    return;
  }

  charts.forEach(function (config) {
    const dataElement = document.getElementById(config.id + '-data');
    const canvas = document.getElementById(config.id + '-chart');
    if (!dataElement || !canvas) {
      return;
    }

    const tooltipId = config.id + '-tooltip';
    const rangeSelection = document.getElementById(config.id + '-range-selection');
    const rangeSelectionText = document.getElementById(config.id + '-range-selection-text');
    const rangeSelectionClear = document.getElementById(config.id + '-range-selection-clear');
    const rate = config.rateKey ? document.getElementById(config.id + '-rate') : null;
    const legend = config.legendId ? document.getElementById(config.legendId) : null;
    let data = window.DashboardCharts.localize(JSON.parse(dataElement.textContent));
    let chart = null;
    const stacked = config.id === 'http-errors-by-route';
    const bucketMinutes = function () {
      return Math.max(1, Number(data.bucketMinutes) || 1);
    };
    const responseRatePerMinute = function (value) {
      return value === null ? null : Number(value) / bucketMinutes();
    };

    const tooltip = function () {
      return window.DashboardCharts.htmlTooltip(data.labels, tooltipId, function (point) {
        return {
          label: point.dataset.label,
          metric: 'Responses (/min)',
          value: Number(point.parsed.y || 0).toLocaleString(undefined, {maximumFractionDigits: 2})
        };
      });
    };

    const datasets = function () {
      return data.datasets.map(function (dataset) {
        return {
          label: dataset.label,
          data: dataset.data.map(responseRatePerMinute),
          backgroundColor: dataset.backgroundColor,
          borderColor: getComputedStyle(document.body).backgroundColor,
          categoryPercentage: 1,
          barPercentage: 1,
          borderWidth: 1,
          borderSkipped: false
        };
      });
    };

    const render = function () {
      if (chart) {
        chart.destroy();
      }
      chart = new Chart(canvas.getContext('2d'), {
        type: 'bar',
        data: {labels: data.labels, datasets: datasets()},
        options: {
          responsive: true,
          maintainAspectRatio: false,
          animation: false,
          scales: {
            x: Object.assign(
              window.DashboardCharts.buildXScale(
                data.labels, data.bucketMinutes, stacked ? undefined : 5),
              {stacked: stacked}),
            y: {
              beginAtZero: true,
              stacked: stacked,
              title: {display: true, text: 'Responses (/min)'},
              ticks: {
                callback: function (value) {
                  return Number(value).toLocaleString(undefined, {maximumFractionDigits: 2});
                }
              }
            }
          },
          plugins: {
            legend: {display: false},
            tooltip: tooltip(),
            sharedCrosshair: window.DashboardCharts.crosshair(data)
          }
        }
      });
      if (legend) {
        window.DashboardCharts.renderSeriesLegend(legend, chart);
      }
    };

    const showRangeSelection = function () {
      const current = new URLSearchParams(window.location.search);
      const from = Date.parse(current.get('from') || '');
      const to = Date.parse(current.get('to') || '');
      if (!rangeSelection || !rangeSelectionText || !Number.isFinite(from) || !Number.isFinite(to)) {
        return;
      }
      rangeSelectionText.textContent = 'Selected: ' + new Date(from).toLocaleString()
        + ' - ' + new Date(to).toLocaleString();
      rangeSelection.hidden = false;
    };

    render();
    window.DashboardCharts.attachRangeSelection(canvas, function () {
      return chart;
    }, function () {
      return data;
    });
    if (rangeSelectionClear) {
      rangeSelectionClear.addEventListener('click', function () {
        const current = new URLSearchParams(window.location.search);
        current.delete('from');
        current.delete('to');
        window.location.href = window.location.pathname + '?' + current.toString();
      });
    }
    showRangeSelection();

    window.addEventListener('insight-top-data', function (event) {
      const next = event.detail[config.dataKey];
      if (!next) {
        return;
      }
      data = window.DashboardCharts.localize(!next.labels.length && event.detail.timeRange
        ? window.DashboardCharts.emptyDataForRange(data, event.detail.timeRange) : next);
      if (rate && config.rateKey) {
        rate.textContent = event.detail[config.rateKey] + ' req/s';
      }
      chart.data.labels = data.labels;
      chart.data.datasets = datasets();
      chart.options.scales.x = Object.assign(
        window.DashboardCharts.buildXScale(
          data.labels, data.bucketMinutes, stacked ? undefined : 5),
        {stacked: stacked});
      chart.options.scales.y.title.text = 'Responses (/min)';
      chart.options.plugins.tooltip = tooltip();
      chart.options.plugins.sharedCrosshair = window.DashboardCharts.crosshair(data);
      chart.update('none');
      if (legend) {
        window.DashboardCharts.renderSeriesLegend(legend, chart);
      }
    });

    window.addEventListener('insight-theme-change', function () {
      window.DashboardCharts.hideHtmlTooltip(tooltipId);
      render();
    });
  });

  const routeDataElement = document.getElementById('http-route-data');
  let routeColorsByLabel = new Map();
  if (routeDataElement) {
    routeColorsByLabel = new Map(JSON.parse(routeDataElement.textContent).datasets.map(function (dataset) {
      return [dataset.label, dataset.backgroundColor];
    }));
  }
  const routeRankingCharts = [];
  let rankingHoverLabel = null;

  const updateRankingHover = function (label) {
    if (rankingHoverLabel === label) {
      return;
    }
    rankingHoverLabel = label;
    routeRankingCharts.forEach(function (chart) {
      chart.update('none');
    });
  };

  const clearRankingHover = function () {
    updateRankingHover(null);
    routeRankingCharts.forEach(function (chart) {
      chart.setActiveElements([]);
      chart.update('none');
    });
  };

  const rankingElementsAtEvent = function (chart, event, elements) {
    if (elements.length) {
      return elements;
    }
    const meta = chart.getDatasetMeta(0);
    let closestIndex = -1;
    let closestDistance = Infinity;
    meta.data.forEach(function (bar, index) {
      const distance = Math.abs(bar.y - event.y);
      if (distance <= bar.height / 2 && distance < closestDistance) {
        closestIndex = index;
        closestDistance = distance;
      }
    });
    return closestIndex < 0 ? [] : [{
      datasetIndex: 0,
      index: closestIndex,
      element: meta.data[closestIndex]
    }];
  };

  window.addEventListener('insight-top-data', function (event) {
    const next = event.detail.httpRoute;
    if (next) {
      routeColorsByLabel = new Map(next.datasets.map(function (dataset) {
        return [dataset.label, dataset.backgroundColor];
      }));
    }
  });

  [
    {id: 'http-route-top-by-time', dataKey: 'httpRouteTopByTime'},
    {id: 'http-route-top-by-mean', dataKey: 'httpRouteTopByMean'}
  ].forEach(function (config) {
    const dataElement = document.getElementById(config.id + '-data');
    const canvas = document.getElementById(config.id + '-chart');
    const chartWrap = canvas ? canvas.closest('.ranking-chart-wrap') : null;
    if (!dataElement || !canvas || !chartWrap) {
      return;
    }

    let data = window.DashboardCharts.localize(JSON.parse(dataElement.textContent));
    let chart = null;

    const render = function () {
      if (chart) {
        const index = routeRankingCharts.indexOf(chart);
        if (index >= 0) {
          routeRankingCharts.splice(index, 1);
        }
        chart.destroy();
      }
      const dataset = data.datasets[0];
      if (!data.labels.length || !dataset) {
        chart = null;
        return;
      }
      chartWrap.style.height = (data.labels.length * 22 + 36) + 'px';

      const maxValue = dataset.data.reduce(function (max, value) {
        return Math.max(max, Number(value) || 0);
      }, 0);
      const durationUnit = window.DashboardCharts.durationUnitFor(maxValue);
      const styles = getComputedStyle(document.documentElement);
      const compactValue = function (value) {
        const absolute = Math.abs(value);
        if (absolute >= 1000000) {
          return (value / 1000000).toFixed(1).replace(/\.0$/, '') + 'm';
        }
        if (absolute >= 1000) {
          return (value / 1000).toFixed(1).replace(/\.0$/, '') + 'k';
        }
        return String(Math.round(value));
      };
      chart = new Chart(canvas.getContext('2d'), {
        type: 'bar',
        data: {
          labels: data.labels,
          datasets: [{
            label: dataset.label,
            data: dataset.data,
            backgroundColor: styles.getPropertyValue('--insight-ranking-bar').trim(),
            hoverBackgroundColor: styles.getPropertyValue('--insight-ranking-hover').trim(),
            borderWidth: 0,
            barPercentage: 1.0,
            categoryPercentage: 1.0,
            maxBarThickness: 20
          }]
        },
        options: {
          indexAxis: 'y',
          responsive: true,
          maintainAspectRatio: false,
          animation: false,
          layout: {
            padding: {left: 68}
          },
          scales: {
            x: {
              beginAtZero: true,
              ticks: {
                callback: function (value) {
                  return window.DashboardCharts.compactDuration(value, durationUnit);
                }
              }
            },
            y: {
              ticks: {
                display: false
              }
            }
          },
          plugins: {
            legend: {display: false},
            tooltip: {enabled: false}
          },
          onHover: function (event, elements) {
            const activeElements = rankingElementsAtEvent(this, event, elements);
            window.DashboardCharts.pointerOnHover(event, activeElements);
            this.setActiveElements(activeElements);
            const label = activeElements.length ? data.labels[activeElements[0].index] : null;
            updateRankingHover(label);
          },
          interaction: {mode: 'nearest', intersect: true}
        },
        plugins: [{
          id: 'http-route-ranking-labels',
          afterDatasetsDraw: function (chart) {
            const context = chart.ctx;
            const colors = window.DashboardCharts.themeColors();
            context.save();
            context.font = '12px sans-serif';
            context.fillStyle = colors.text;
            context.lineJoin = 'round';
            context.textBaseline = 'middle';
            chart.getDatasetMeta(0).data.forEach(function (bar, index) {
              const labelX = bar.base + 8;
              const valueX = bar.base - 8;
              const value = compactValue(dataset.data[index]);
              context.fillText(data.labels[index], labelX, bar.y);
              context.textAlign = 'right';
              context.fillText(value, valueX, bar.y);
              const routeColor = routeColorsByLabel.get(data.labels[index]);
              if (rankingHoverLabel === data.labels[index] && routeColor) {
                context.fillStyle = routeColor;
                const markerSize = 14;
                context.fillRect(
                  valueX - context.measureText(value).width - markerSize - 4,
                  bar.y - markerSize / 2, markerSize, markerSize);
                context.fillStyle = colors.text;
              }
              context.textAlign = 'left';
            });
            context.restore();
          }
        }]
      });
      routeRankingCharts.push(chart);
    };

    render();
    window.addEventListener('insight-top-data', function (event) {
      const next = event.detail[config.dataKey];
      if (!next) {
        return;
      }
      data = window.DashboardCharts.localize(next);
      render();
    });
    canvas.onmouseleave = clearRankingHover;
    canvas.onpointerleave = clearRankingHover;
    window.addEventListener('insight-theme-change', render);
  });
})();
