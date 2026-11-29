# API BugunAL

Базовый путь `/api`. JSON, cookie `JSESSIONID`, ошибки `{"message":"..."}`. Перед изменяющими запросами получите `GET /auth/csrf` и передавайте возвращённый `token` в заголовке `headerName`. После завершения сессии получите новый CSRF-токен.

| Метод | Путь | Тело / результат |
|---|---|---|
| GET | `/auth/csrf` | `{token, headerName}` |
| POST | `/auth/register` | `{name,email,phone,password}` → `{challengeId,expiresAt,message}` |
| POST | `/auth/register/verify` | `{challengeId,code}` → регистрация |
| POST | `/auth/login` | `{email,password}` → профиль или `{twoFactorRequired:true,challenge:{challengeId,expiresAt,message}}` |
| POST | `/auth/login/verify` | `{challengeId,code}` → профиль и сессия |
| POST | `/auth/password/forgot` | `{email}` → `{challengeId,message}`, одинаковое сообщение для неизвестного адреса |
| POST | `/auth/password/reset` | `{challengeId,code,password}` → новый пароль, завершение сессий |
| POST | `/logout` | Завершение текущей сессии, 204 |
| GET | `/profile` | Безопасные данные текущего пользователя, без хешей |
| PATCH | `/profile` | `{name,phone}` |
| POST | `/profile/password` | `{currentPassword,password}` |
| POST | `/profile/email` | `{email,password}` → challenge на новый адрес |
| POST | `/profile/email/verify` | `{challengeId,code}` |
| POST | `/profile/two-factor` | `{password,enabled:true/false}` → challenge |
| POST | `/profile/two-factor/verify?enabled=true` | `{challengeId,code}`, значение enabled должно совпадать с запросом |
| GET | `/buyer/access` | Проверка роли USER |
| GET | `/seller/access` | Проверка роли SELLER после смены временного пароля |
| GET | `/admin/users?search=...` | Поиск пользователей, до 100 записей |
| PATCH | `/admin/users/{id}/block` | `{blocked:true/false}`, самоблокировка запрещена |
| GET | `/admin/establishments` | Список заведений, до 100 записей |
| POST | `/admin/establishments` | `{name,address}` → `{id,message}` |
| POST | `/admin/sellers` | `{name,email,phone,establishmentId}` → `{id,message}`, пароль отправляется письмом |

Действия администратора с заказами и заведениями описаны в разделе «Администратор» ниже.

Повторная отправка: повторите исходный запрос регистрации, входа, восстановления или изменения профиля через 60 секунд. Используйте новый `challengeId`; старый код перестаёт действовать. Роли в ответах: `USER` — покупатель, `SELLER` — сотрудник, `ADMIN` — администратор. Публичной регистрации привилегированных ролей нет.

Коды ответов: 400 — неверные данные/код, 401 — нет сессии/неверный пароль, 403 — роль/блокировка/CSRF/обязательная смена пароля, 409 — конфликт e-mail, 429 — превышен лимит, 503 — SMTP недоступен. Во время обязательной смены пароля доступны только профиль, смена пароля, CSRF и выход.

## Кабинет сотрудника заведения (ТЗ 4.3, 4.4)

Только роль `SELLER`, работа только со своим заведением. Формы с фото — `multipart/form-data`, CSRF-заголовок обязателен.

| Метод | Путь | Тело / результат |
|---|---|---|
| GET | `/seller/establishment` | Сведения о своём заведении |
| POST | `/seller/establishment` | `name,type,address,phone,openingHours,description`, файл `logo`, `removeLogo=true` |
| GET | `/seller/offers` | Предложения своего заведения со статусом: ACTIVE, SOLD_OUT, WITHDRAWN, FINISHED |
| GET | `/seller/offers/{id}` | Одно предложение; чужое — 404 |
| POST | `/seller/offers` | `title,composition,allergens,originalPrice,price,portions,pickupDate,categoryId`, файлы `photos` (1–3, JPG/PNG до 5 МБ) → `{id,message}`. Окно выдачи берётся из часов работы заведения и фиксируется в предложении |
| POST | `/seller/offers/{id}` | Те же поля; после первой продажи цену и дату выдачи менять нельзя (409), окно выдачи сохраняется |
| POST | `/seller/offers/{id}/withdraw` | Снять с продажи; оплаченные заказы остаются в силе |
| GET | `/seller/images/{id}` | Логотип или фото набора своего заведения; чужое — 404 |
| POST | `/seller/offers/{id}/cancel` | `{reason}` — отменить предложение с оплаченными заказами: заказы отменяются, деньги возвращаются, покупатели получают письмо. Не позднее чем за 60 минут до начала выдачи (409) |
| POST | `/seller/orders/check` | `{code, orderId?}` → `{id,number,title,quantity,buyerName,pickupDate,pickupStart,pickupEnd,inWindow}`. Ищет оплаченный заказ своего заведения; `orderId` передаётся при сканировании QR-кода. 404 — код не найден, 429 — после 10 неверных кодов за 15 минут проверка блокируется на 15 минут |
| POST | `/seller/orders/{id}/issue` | Отметить заказ выданным. Только в окно выдачи (409), повторная выдача — 409 |

## Покупатель: заказы и оплата (ТЗ 4.6, 4.7, 4.10)

Только роль `USER`.

| Метод | Путь | Тело / результат |
|---|---|---|
| POST | `/orders` | `{offerId, quantity}` (1–5) → `{id, existing}`. Порции списываются сразу, бронь держится 3 минуты. Повторное нажатие возвращает тот же заказ (`existing:true`); второй неоплаченный заказ — 409; порций не хватает — 409 |
| GET | `/orders/{id}` | `{id,number,status,statusTitle,refund,refundTitle}` — для опроса статуса после оплаты |
| POST | `/orders/{id}/pay` | `{agree:true}` — согласие с правилами отмены обязательно → `{url}` страницы оплаты |
| POST | `/orders/{id}/cancel` | Отменить заказ: неоплаченный — в любой момент, оплаченный — до начала окна выдачи (иначе 409). Деньги возвращаются автоматически |

Статусы заказа: `AWAITING_PAYMENT` → `PAID` → `ISSUED`; также `CANCELLED` и `EXPIRED` (не забран до конца окна). Статус возврата: `NONE`, `PENDING`, `REFUNDED`, `FAILED`.

### Подтверждение оплаты

`POST /api/payments/callback` — вызывает платёжная служба. Без сессии и CSRF; тело JSON подписано HMAC-SHA256 секретом `PAYMENT_SECRET`, подпись в заголовке `X-Signature` (hex).

```json
{"paymentId":"<uuid>","orderId":"<uuid>","amount":"250.00","currency":"KGS","result":"SUCCEEDED"}
```

Ответ `{status, message}`: `paid` — заказ оплачен, код выдан; `duplicate` — повторное подтверждение, ничего не меняется; `refund` — бронь уже истекла, деньги возвращены; `ignored` — платёж не прошёл. Неверная подпись или сумма — 400.

### Учебная платёжная служба

Вместо реального эквайринга используется встроенная учебная служба EduPay (`/pay/{id}`, интерфейс `PaymentGateway`). Деньги не списываются. Тестовые карты (срок — любой будущий, CVC — любые 3 цифры):

| Карта | Результат |
|---|---|
| `4111 1111 1111 1111`, `5555 5555 5555 4444` | Оплата проходит |
| `4000 0000 0000 0002` | Банк отклоняет оплату |
| `4000 0000 0000 0119` | Оплата проходит, возврат не проходит (для проверки ручного возврата) |

## Администратор (ТЗ 4.15)

Только роль `ADMIN`. Каждое действие записывается в журнал с причиной.

| Метод | Путь | Тело / результат |
|---|---|---|
| PATCH | `/admin/establishments/{id}` | `{name,address}` |
| POST | `/admin/establishments/{id}/block` | `{blocked, reason}`; при блокировке активные предложения снимаются, оплаченные заказы остаются в силе |
| POST | `/admin/offers/{id}/withdraw` | `{reason}` — снять предложение с витрины |
| POST | `/admin/offers/{id}/cancel` | `{reason}` — отменить предложение вместе с оплаченными заказами и вернуть деньги (в любое время) |
| POST | `/admin/orders/{id}/refund` | `{reason}` — повторить возврат через платёжную службу |
| POST | `/admin/orders/{id}/refund-manual` | `{reason}` — отметить, что деньги возвращены вручную вне сервиса |

## Сроки и лимиты

Задаются в `application.yaml` (`app.orders.*`): бронь — 3 минуты; бронирование закрывается за 30 минут до конца выдачи; напоминание — за 30 минут до начала; сотрудник отменяет предложение не позднее чем за 60 минут до начала; до 5 порций в заказе. Планировщик запускается каждые 5 секунд: снимает истёкшие брони, переводит незабранные заказы в `EXPIRED`, отправляет напоминания, повторяет неудавшиеся возвраты и письма (до 10 попыток с увеличивающимся интервалом).

## Категории и каталог

| Метод | Путь | Тело / результат |
|---|---|---|
| GET | `/catalog?category=<id>&q=&type=&min=&max=&until=&sort=` | Наборы, доступные для бронирования; `category` — фильтр по категории |
| GET | `/catalog/categories` | Доступные категории с числом наборов |
| GET | `/admin/categories` | Все категории (администратор) |
| POST | `/admin/categories` | `{name, icon}` → `{id,message}`; название уникально, иконка — из списка |
| PATCH | `/admin/categories/{id}` | `{name, icon, sortOrder}` |
| POST | `/admin/categories/{id}/active` | `{active:false}` — скрыть: не предлагается для новых наборов и не показывается в фильтре |
| DELETE | `/admin/categories/{id}` | Удалить можно только категорию без наборов (иначе 409 — только скрыть) |

## Отчёты Excel

Файлы `.xlsx` скачиваются по обычной ссылке (сессия, без `/api`). Период `from`, `to` (ГГГГ-ММ-ДД), по умолчанию последние 30 дней, не длиннее года. Итоги — формулы Excel.

| Путь | Роль | Листы |
|---|---|---|
| `/seller/report.xlsx` | Сотрудник (своё заведение) | Итоги, По дням (с диаграммой), По наборам, По категориям, Заказы |
| `/admin/reports/service.xlsx` | Администратор | Итоги, По дням, По заведениям, По категориям, Заказы |
| `/admin/reports/payments.xlsx` | Администратор | Реестр оплат и возвратов; итог — только успешные операции |

Страницы со списками принимают параметр `page` (с 1); номер за пределами списка открывает последнюю страницу.
