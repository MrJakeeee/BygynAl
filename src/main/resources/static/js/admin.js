// Действия администратора (ТЗ 4.15): каждое необратимое действие подтверждается в диалоге (5.5.4),
// причина пишется в журнал действий (4.15.7).
//
// Кнопка описывает действие атрибутами:
//   data-action="/admin/offers/{id}/withdraw"  — адрес API (без /api)
//   data-method="POST"                          — метод (по умолчанию POST)
//   data-title, data-text                       — заголовок и пояснение диалога
//   data-reason="required|optional"             — поле «Причина»
//   data-fields="name:Название|address:Адрес"   — дополнительные поля формы; значения — в data-value-<поле>
//   data-payload='{"blocked":true}'             — постоянные поля запроса
import {api, toast} from '/js/site.js';

const dialog = document.querySelector('#action-dialog');
const form = document.querySelector('#action-form');
let button = null;

const escape = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));

document.querySelectorAll('[data-action]').forEach(b => b.addEventListener('click', () => {
  button = b;
  dialog.querySelector('h2').textContent = b.dataset.title;
  dialog.querySelector('[data-text]').textContent = b.dataset.text || '';
  let html = '';
  for (const field of (b.dataset.fields || '').split('|').filter(Boolean)) {
    const [name, label] = field.split(':');
    html += '<label for="action-' + name + '">' + escape(label) + '</label><input id="action-' + name + '" name="' + name + '" required maxlength="300" value="' + escape(b.dataset['value' + name[0].toUpperCase() + name.slice(1)]) + '">';
  }
  if (b.dataset.reason) html += '<label for="action-reason">Причина' + (b.dataset.reason === 'required' ? '' : ' (необязательно)') + '</label><input id="action-reason" name="reason" maxlength="300"' + (b.dataset.reason === 'required' ? ' required' : '') + '>';
  form.querySelector('[data-fields]').innerHTML = html;
  form.querySelector('.form-error').hidden = true;
  form.querySelector('[type=submit]').textContent = b.dataset.confirm || 'Подтвердить';
  dialog.showModal();
}));

form?.addEventListener('submit', async e => {
  e.preventDefault();
  const submit = form.querySelector('[type=submit]');
  const error = form.querySelector('.form-error');
  submit.disabled = true; error.hidden = true;
  try {
    const body = Object.assign(JSON.parse(button.dataset.payload || '{}'), Object.fromEntries(new FormData(form)));
    const result = await api(button.dataset.action, button.dataset.method || 'POST', body);
    dialog.close();
    toast(result.message || 'Готово');
    setTimeout(() => location.reload(), 600);
  } catch (err) {
    error.textContent = err.message; error.hidden = false;
  } finally { submit.disabled = false; }
});

// Фильтры с выпадающими списками применяются сразу.
document.querySelectorAll('form[data-autosubmit] select').forEach(s => s.addEventListener('change', () => s.form.requestSubmit()));

// Категории: добавление и изменение (название, иконка, порядок).
const categoryDialog = document.querySelector('#category-dialog');
const categoryForm = document.querySelector('#category-form');
let categoryId = null;
document.querySelectorAll('[data-category-edit]').forEach(b => b.addEventListener('click', () => {
  categoryId = b.dataset.id || null;
  categoryDialog.querySelector('h2').textContent = b.dataset.title;
  categoryForm.elements.name.value = b.dataset.name || '';
  categoryForm.elements.sortOrder.value = b.dataset.sort || '';
  const icon = categoryForm.querySelector(`[name=icon][value="${b.dataset.icon || 'box'}"]`);
  if (icon) icon.checked = true;
  categoryForm.querySelector('.form-error').hidden = true;
  categoryDialog.showModal();
}));
categoryForm?.addEventListener('submit', async e => {
  e.preventDefault();
  const submit = categoryForm.querySelector('[type=submit]'), error = categoryForm.querySelector('.form-error');
  submit.disabled = true; error.hidden = true;
  const sort = categoryForm.elements.sortOrder.value;
  const body = {name: categoryForm.elements.name.value, icon: categoryForm.elements.icon.value, sortOrder: sort === '' ? null : Number(sort)};
  try {
    const result = categoryId ? await api('/admin/categories/' + encodeURIComponent(categoryId), 'PATCH', body)
                              : await api('/admin/categories', 'POST', body);
    categoryDialog.close();
    toast(result.message || 'Готово');
    setTimeout(() => location.reload(), 600);
  } catch (err) {
    error.textContent = err.message; error.hidden = false;
  } finally { submit.disabled = false; }
});
