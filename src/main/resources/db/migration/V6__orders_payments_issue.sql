-- ТЗ 4.6–4.15: бронирование, оплата, выдача, отмена и возврат, письма, администрирование.

-- 4.3.3, 4.15.2: заблокированное заведение не показывается в каталоге.
ALTER TABLE establishments ADD COLUMN blocked boolean NOT NULL DEFAULT false;

-- 4.15.3: администратор снимает предложение с указанием причины.
ALTER TABLE offers ADD COLUMN withdraw_reason varchar(300);

-- Номер заказа для покупателя и сотрудника («Заказ №1001»).
CREATE SEQUENCE order_numbers START WITH 1001;
ALTER TABLE orders ADD COLUMN order_number bigint;
ALTER TABLE orders ADD CONSTRAINT orders_number_unique UNIQUE (order_number);
ALTER TABLE orders ADD COLUMN created_at timestamptz NOT NULL DEFAULT now();
-- Кто и почему отменил заказ: BUYER, SELLER, ADMIN или SYSTEM (планировщик).
ALTER TABLE orders ADD COLUMN cancelled_at timestamptz;
ALTER TABLE orders ADD COLUMN cancelled_by varchar(20);
ALTER TABLE orders ADD COLUMN cancel_reason varchar(300);
-- 4.12, 7.6.4: напоминание за 30 минут отправляется один раз.
ALTER TABLE orders ADD COLUMN reminder_sent boolean NOT NULL DEFAULT false;
CREATE INDEX orders_code ON orders(pickup_code, status);

-- Платежи и возвраты: PENDING → SUCCEEDED / FAILED.
ALTER TABLE payments ADD COLUMN reason varchar(300);
ALTER TABLE payments ADD COLUMN created_by uuid;
ALTER TABLE payments ADD COLUMN finished_at timestamptz;
ALTER TABLE payments ADD COLUMN error varchar(300);
-- Для возврата: идентификатор исходного платежа в платёжной службе.
ALTER TABLE payments ADD COLUMN refund_of varchar(100);
ALTER TABLE payments ADD CONSTRAINT payments_status_check CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED'));

-- 4.15.7: в журнале администратора хранится и причина действия.
ALTER TABLE admin_audit ADD COLUMN details varchar(500);

-- 4.12.3: письма сначала записываются сюда; не ушедшие повторяет планировщик.
CREATE TABLE email_outbox (
    id uuid PRIMARY KEY,
    recipient varchar(254) NOT NULL,
    subject varchar(200) NOT NULL,
    body varchar(8000) NOT NULL,
    qr_order_id uuid,
    attempts integer NOT NULL DEFAULT 0,
    last_error varchar(500),
    created_at timestamptz NOT NULL DEFAULT now(),
    -- после ошибки следующая попытка откладывается: 1, 2, 4 … минут (не больше часа)
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    sent_at timestamptz
);
CREATE INDEX email_outbox_pending ON email_outbox(sent_at, next_attempt_at);

-- 4.9.6: неверные вводы кода сотрудником (FAIL) и блокировки проверки (LOCK).
CREATE TABLE code_attempts (
    id uuid PRIMARY KEY,
    staff_id uuid NOT NULL REFERENCES app_users(id),
    kind varchar(10) NOT NULL CHECK (kind IN ('FAIL', 'LOCK')),
    attempted_at timestamptz NOT NULL
);
CREATE INDEX code_attempts_staff ON code_attempts(staff_id, attempted_at);

-- Учебная платёжная служба (3.5). Это её собственные данные, а не данные заказов:
-- в реальной системе они хранятся у банка. Номер карты не хранится, только последние 4 цифры.
CREATE TABLE training_payments (
    id uuid PRIMARY KEY,
    order_id uuid NOT NULL,
    amount numeric(10,2) NOT NULL CHECK (amount > 0),
    status varchar(20) NOT NULL CHECK (status IN ('NEW', 'SUCCEEDED', 'FAILED')),
    card_last4 varchar(4),
    refunds_fail boolean NOT NULL DEFAULT false,
    refunded numeric(10,2) NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL,
    paid_at timestamptz
);
