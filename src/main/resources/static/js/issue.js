// Выдача заказа сотрудником (ТЗ 4.9): ввод кода или сканирование QR-кода камерой.
// QR-код заказа содержит строку «BUGUNAL|<номер заказа>|<код>». Проверку и выдачу выполняет сервер.
import {api, toast} from '/js/site.js';

const form = document.querySelector('[data-code-form]');
const card = document.querySelector('[data-issue-card]');
const formError = form.querySelector('.form-error');
let current = null;

const time = value => String(value).slice(0, 5);
const date = value => value.split('-').reverse().join('.');

async function check(code, orderId) {
  formError.hidden = true;
  try {
    current = await api('/seller/orders/check', 'POST', {code, orderId: orderId || null});
    card.querySelector('[data-field=title]').textContent = current.title;
    card.querySelector('[data-field=number]').textContent = '№' + current.number;
    card.querySelector('[data-field=buyer]').textContent = current.buyerName;
    card.querySelector('[data-field=quantity]').textContent = current.quantity;
    card.querySelector('[data-field=window]').textContent = date(current.pickupDate) + ', ' + time(current.pickupStart) + '–' + time(current.pickupEnd);
    card.querySelector('[data-window-warning]').hidden = current.inWindow;
    card.querySelector('[data-issue]').disabled = !current.inWindow;
    card.querySelector('[data-issue-error]').hidden = true;
    card.hidden = false;
    card.scrollIntoView({block: 'nearest'});
  } catch (e) {
    card.hidden = true;
    formError.textContent = e.message; formError.hidden = false;
  }
}

form.addEventListener('submit', e => { e.preventDefault(); check(form.elements.code.value.trim()); });

const dialog = document.querySelector('#issue-dialog');
card.querySelector('[data-issue]').addEventListener('click', () => {
  document.querySelector('#issue-description').textContent = 'Заказ №' + current.number + ' для ' + current.buyerName + ' будет отмечен как выданный. Повторно выдать его будет нельзя.';
  dialog.querySelector('.form-error').hidden = true;
  dialog.showModal();
});
document.querySelector('#issue-form').addEventListener('submit', async e => {
  e.preventDefault();
  const button = e.target.querySelector('[type=submit]');
  const error = e.target.querySelector('.form-error');
  button.disabled = true; error.hidden = true;
  try {
    await api('/seller/orders/' + encodeURIComponent(current.id) + '/issue', 'POST');
    dialog.close();
    toast('Заказ №' + current.number + ' выдан');
    reset();
  } catch (err) {
    error.textContent = err.message; error.hidden = false;
  } finally { button.disabled = false; }
});

function reset() {
  current = null; card.hidden = true; form.reset(); form.elements.code.focus();
}
card.querySelector('[data-issue-reset]').addEventListener('click', reset);

// ---------- сканер QR-кода ----------
const scanner = document.querySelector('.scanner');
const video = scanner.querySelector('video');
let stream = null, timer = null;

async function startScan() {
  if (!('BarcodeDetector' in window) || !navigator.mediaDevices?.getUserMedia) {
    document.querySelector('[data-scan-unsupported]').hidden = false;
    return;
  }
  try {
    const detector = new window.BarcodeDetector({formats: ['qr_code']});
    stream = await navigator.mediaDevices.getUserMedia({video: {facingMode: 'environment'}});
    video.srcObject = stream; await video.play();
    scanner.hidden = false;
    timer = setInterval(async () => {
      const codes = await detector.detect(video).catch(() => []);
      const text = codes[0]?.rawValue || '';
      const match = /^BUGUNAL\|([0-9a-f-]{36})\|(\d{6})$/i.exec(text);
      if (match) { stopScan(); form.elements.code.value = match[2]; check(match[2], match[1]); }
    }, 300);
  } catch (e) {
    toast('Нет доступа к камере. Разрешите доступ или введите код вручную');
    stopScan();
  }
}

function stopScan() {
  clearInterval(timer); timer = null;
  stream?.getTracks().forEach(t => t.stop()); stream = null;
  scanner.hidden = true;
}

document.querySelector('[data-scan]').addEventListener('click', startScan);
document.querySelector('[data-scan-stop]').addEventListener('click', stopScan);
