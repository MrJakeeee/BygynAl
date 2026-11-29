-- Категории наборов: ими управляет администратор, сотрудник выбирает категорию для набора,
-- покупатель фильтрует по ним каталог.
CREATE TABLE categories (
    id uuid PRIMARY KEY,
    name varchar(60) NOT NULL,
    icon varchar(30) NOT NULL,
    sort_order integer NOT NULL DEFAULT 0,
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT categories_name_unique UNIQUE (name)
);

INSERT INTO categories (id, name, icon, sort_order) VALUES
    ('7b1f0c1e-0000-4000-8000-000000000001', 'Выпечка', 'croissant', 10),
    ('7b1f0c1e-0000-4000-8000-000000000002', 'Готовые блюда', 'meal', 20),
    ('7b1f0c1e-0000-4000-8000-000000000003', 'Супы', 'soup', 30),
    ('7b1f0c1e-0000-4000-8000-000000000004', 'Салаты', 'salad', 40),
    ('7b1f0c1e-0000-4000-8000-000000000005', 'Пицца и паста', 'pizza', 50),
    ('7b1f0c1e-0000-4000-8000-000000000006', 'Десерты', 'cake', 60),
    ('7b1f0c1e-0000-4000-8000-000000000007', 'Напитки', 'coffee', 70),
    ('7b1f0c1e-0000-4000-8000-000000000008', 'Другое', 'box', 1000);

-- Уже размещённые наборы получают категорию «Другое»; дальше категория обязательна.
ALTER TABLE offers ADD COLUMN category_id uuid REFERENCES categories(id);
UPDATE offers SET category_id = '7b1f0c1e-0000-4000-8000-000000000008';
ALTER TABLE offers ALTER COLUMN category_id SET NOT NULL;
CREATE INDEX offers_category ON offers(category_id);

-- Индексы для постраничного вывода списков по дате.
CREATE INDEX orders_buyer_created ON orders(buyer_id, created_at);
CREATE INDEX payments_created ON payments(created_at);
CREATE INDEX admin_audit_occurred ON admin_audit(occurred_at);
