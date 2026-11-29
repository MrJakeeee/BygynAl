// Заказы покупателя: бронирование, таймер брони, переход к оплате, отмена (ТЗ 4.6, 4.7, 4.10).
// Решения принимает сервер; здесь только отправка запросов и показ ответа.
import {api, toast} from '/js/site.js';

// ---------- «Оплатить и забронировать» на странице набора ----------
const reserve = document.querySelector('[data-reserve-offer]');
reserve?.addEventListener('click', async () => {
  if (reserve.dataset.guest === 'true') { location.href = '/login'; return; }
  const error = document.querySelector('[data-reserve-error]');
  error.hidden = true; reserve.disabled = true;
  try {
    const quantity = Number(document.querySelector('[data-offer-quantity]')?.value) || 1;
    const result = await api('/orders', 'POST', {offerId: reserve.dataset.reserveOffer, quantity});
    location.href = '/orders/' + encodeURIComponent(result.id);
  } catch (e) {
    error.textContent = e.message; error.hidden = false; reserve.disabled = false;
  }
});

// ---------- таймер брони (4.6.5) ----------
const timer = document.querySelector('[data-deadline]');
if (timer) {
  // Разница между часами сервера и браузера, чтобы таймер не зависел от неточных часов телефона.
  const offset = Number(timer.dataset.now) - Date.now();
  const deadline = Number(timer.dataset.deadline);
  const tick = () => {
    const left = Math.max(0, deadline - (Date.now() + offset));
    const seconds = Math.ceil(left / 1000);
    timer.textContent = String(Math.floor(seconds / 60)).padStart(2, '0') + ':' + String(seconds % 60).padStart(2, '0');
    timer.closest('.reservation-timer')?.classList.toggle('urgent', seconds <= 30);
    if (left <= 0) { clearInterval(handle); setTimeout(() => location.reload(), 1500); }
  };
  const handle = setInterval(tick, 250);
  tick();
}

// ---------- переход к оплате (4.7.2) ----------
const payForm = document.querySelector('[data-pay-form]');
payForm?.addEventListener('submit', async e => {
  e.preventDefault();
  const button = payForm.querySelector('[type=submit]');
  const error = payForm.querySelector('.form-error');
  error.hidden = true; button.disabled = true;
  try {
    const result = await api('/orders/' + encodeURIComponent(payForm.dataset.orderId) + '/pay', 'POST', {agree: payForm.elements.agree.checked});
    location.href = result.url;
  } catch (err) {
    error.textContent = err.message; error.hidden = false; button.disabled = false;
  }
});

// ---------- отмена заказа с подтверждением (5.5.4) ----------
const cancelDialog = document.querySelector('#cancel-dialog');
document.querySelector('[data-cancel-order]')?.addEventListener('click', () => {
  cancelDialog.querySelector('.form-error').hidden = true;
  cancelDialog.showModal();
});
document.querySelector('#cancel-form')?.addEventListener('submit', async e => {
  e.preventDefault();
  const button = e.target.querySelector('[type=submit]');
  const error = e.target.querySelector('.form-error');
  error.hidden = true; button.disabled = true;
  try {
    const result = await api('/orders/' + encodeURIComponent(e.target.dataset.orderId) + '/cancel', 'POST');
    toast(result.message);
    location.replace(location.pathname);
  } catch (err) {
    error.textContent = err.message; error.hidden = false; button.disabled = false;
  }
});
