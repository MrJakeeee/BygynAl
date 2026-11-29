// Главная страница: обратный отсчёт до закрытия бронирования и мгновенное применение фильтров.
// Время закрытия брони приходит с сервера по Бишкеку (UTC+6).

const plural = (n, one, few, many) => {
  const d = n % 10, h = n % 100;
  return d === 1 && h !== 11 ? one : d >= 2 && d <= 4 && (h < 12 || h > 14) ? few : many;
};

function left(until) {
  const ms = until - Date.now();
  if (ms <= 0) return null;
  const minutes = Math.ceil(ms / 60000), h = Math.floor(minutes / 60), m = minutes % 60;
  return h > 0 ? `${h} ${plural(h, 'час', 'часа', 'часов')} ${m} мин` : `${m} ${plural(m, 'минута', 'минуты', 'минут')}`;
}

const timers = [...document.querySelectorAll('[data-countdown]')].map(el => ({ el, until: new Date(el.dataset.countdown + '+06:00').getTime() }));
function tick() {
  for (const t of timers) {
    const text = left(t.until);
    t.el.textContent = text ? 'Бронь закроется через ' + text : 'Бронирование закрыто';
    t.el.classList.toggle('urgent', !text || t.until - Date.now() < 60 * 60000);
  }
}
if (timers.length) { tick(); setInterval(tick, 30000); }

document.querySelector('.catalog-filters select[name=type]')?.addEventListener('change', e => e.target.form.requestSubmit());
