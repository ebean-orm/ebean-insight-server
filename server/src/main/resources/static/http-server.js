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

    const tooltip = function () {
      return window.DashboardCharts.htmlTooltip(data.labels, tooltipId, function (point) {
        return {
          label: point.dataset.label,
          metric: 'Responses',
          value: Math.round(point.parsed.y || 0).toLocaleString()
        };
      });
    };

    const datasets = function () {
      return data.datasets.map(function (dataset) {
        return {
          label: dataset.label,
          data: dataset.data,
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
              window.DashboardCharts.buildXScale(data.labels, data.bucketMinutes),
              {stacked: stacked}),
            y: {
              beginAtZero: true,
              stacked: stacked,
              title: {display: true, text: 'Responses per ' + bucketMinutes() + 'min'},
              ticks: {
                callback: function (value) {
                  return Number(value).toLocaleString();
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
        rate.textContent = event.detail[config.rateKey] + ' responses/s';
      }
      chart.data.labels = data.labels;
      chart.data.datasets = datasets();
      chart.options.scales.x = Object.assign(
        window.DashboardCharts.buildXScale(data.labels, data.bucketMinutes),
        {stacked: stacked});
      chart.options.scales.y.title.text = 'Responses per ' + bucketMinutes() + 'min';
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
})();
