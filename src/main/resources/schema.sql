-- 1. Пользователи
CREATE TABLE IF NOT EXISTS users (
                                     id            bigserial PRIMARY KEY,
                                     login         varchar(50)  NOT NULL UNIQUE,
    password_hash varchar(100) NOT NULL,
    role          varchar(10)  NOT NULL CHECK (role IN ('CLIENT','DRIVER','ADMIN')),
    name          varchar(100) NOT NULL,
    is_virtual    boolean      NOT NULL DEFAULT false,
    is_demo       boolean      NOT NULL DEFAULT false,
    created_at    timestamp    NOT NULL DEFAULT now()
    );

-- Existing databases created before DEMO ownership was introduced keep all rows as non-DEMO.
ALTER TABLE users ADD COLUMN IF NOT EXISTS is_demo boolean NOT NULL DEFAULT false;

-- 2. Водители
CREATE TABLE IF NOT EXISTS drivers (
                                       user_id   bigint PRIMARY KEY REFERENCES users(id),
    rating    int NOT NULL CHECK (rating BETWEEN 0 AND 120),
    style     varchar(4) NOT NULL DEFAULT 'FREE' CHECK (style IN ('FIX','FREE')),
    is_busy   boolean NOT NULL DEFAULT false,
    is_online boolean NOT NULL DEFAULT false,
    lat       double precision,
    lon       double precision
    );

-- 3. Зоны-посты
CREATE TABLE IF NOT EXISTS zones (
                                     id   bigserial PRIMARY KEY,
                                     name varchar(100) NOT NULL,
    lat  double precision NOT NULL,
    lon  double precision NOT NULL
    );

-- 4. Смены на постах
CREATE TABLE IF NOT EXISTS shifts (
                                      id         bigserial PRIMARY KEY,
                                      driver_id  bigint NOT NULL REFERENCES drivers(user_id),
    zone_id    bigint NOT NULL REFERENCES zones(id),
    shift_date date   NOT NULL,
    status     varchar(10) NOT NULL DEFAULT 'BOOKED'
    CHECK (status IN ('BOOKED','ACTIVE','LEFT','DONE')),
    UNIQUE (driver_id, shift_date)
    );

-- 5. Заказы
CREATE TABLE IF NOT EXISTS orders (
                                      id         bigserial PRIMARY KEY,
                                      client_id  bigint NOT NULL REFERENCES users(id),
    driver_id  bigint REFERENCES drivers(user_id),
    type       varchar(10) NOT NULL CHECK (type IN ('PASSENGER','PARCEL')),
    status     varchar(25) NOT NULL CHECK (status IN (
                                           'SEARCHING','OFFERED','DRIVER_EN_ROUTE','IN_PROGRESS',
                                           'WAITING_AT_STOP','COMPLETED','CANCELLED_BY_CLIENT',
                                           'CANCELLED_BY_DRIVER','NO_DRIVER_FOUND')),
    from_lat   double precision NOT NULL,
    from_lon   double precision NOT NULL,
    to_lat     double precision NOT NULL,
    to_lon     double precision NOT NULL,
    price      numeric(10,2),
    created_at timestamp NOT NULL DEFAULT now()
    );

-- DEMO ownership must be explicit; never infer it from users.is_virtual.
ALTER TABLE orders ADD COLUMN IF NOT EXISTS is_demo boolean NOT NULL DEFAULT false;

-- 6. Остановки заказа
CREATE TABLE IF NOT EXISTS order_stops (
                                           id           bigserial PRIMARY KEY,
                                           order_id     bigint NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    seq          int    NOT NULL,
    lat          double precision NOT NULL,
    lon          double precision NOT NULL,
    wait_seconds int    NOT NULL DEFAULT 0
    );

-- 7. История смен статуса
CREATE TABLE IF NOT EXISTS order_status_history (
                                                    id         bigserial PRIMARY KEY,
                                                    order_id   bigint NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    status     varchar(25) NOT NULL,
    changed_at timestamp(3) NOT NULL DEFAULT now()
    );
CREATE INDEX IF NOT EXISTS idx_osh_order_status
    ON order_status_history (order_id, status);

-- 8. Предложения заказов водителям
CREATE TABLE IF NOT EXISTS offers (
                                      id          bigserial PRIMARY KEY,
                                      order_id    bigint NOT NULL REFERENCES orders(id),
    driver_id   bigint NOT NULL REFERENCES drivers(user_id),
    offered_at  timestamp NOT NULL DEFAULT now(),
    result      varchar(10) NOT NULL DEFAULT 'PENDING'
    CHECK (result IN ('PENDING','ACCEPTED','REJECTED','TIMEOUT')),
    answered_at timestamp
    );

-- 9. Отзывы
CREATE TABLE IF NOT EXISTS reviews (
                                       id         bigserial PRIMARY KEY,
                                       order_id   bigint NOT NULL UNIQUE REFERENCES orders(id),
    driver_id  bigint NOT NULL REFERENCES drivers(user_id),
    client_id  bigint NOT NULL REFERENCES users(id),
    stars      int NOT NULL CHECK (stars BETWEEN 1 AND 5),
    created_at timestamp NOT NULL DEFAULT now()
    );

-- 10. Заработок водителей
CREATE TABLE IF NOT EXISTS earnings (
id         bigserial PRIMARY KEY,
    driver_id  bigint NOT NULL REFERENCES drivers(user_id),
    order_id   bigint REFERENCES orders(id),
    kind       varchar(20) NOT NULL
               CHECK (kind IN ('RIDE','COMMISSION','SALARY','BONUS','PENALTY')),
    amount     numeric(10,2) NOT NULL,
    note       varchar(200),
    created_at timestamp NOT NULL DEFAULT now()
);

-- 11. Уведомления
CREATE TABLE IF NOT EXISTS notifications (
                                             id         bigserial PRIMARY KEY,
                                             user_id    bigint NOT NULL REFERENCES users(id),
    type       varchar(30)  NOT NULL,
    text       varchar(300) NOT NULL,
    is_read    boolean NOT NULL DEFAULT false,
    created_at timestamp NOT NULL DEFAULT now()
    );

-- 12. Перекрёстки
CREATE TABLE IF NOT EXISTS road_nodes (
                                          id  bigint PRIMARY KEY,
                                          lat double precision NOT NULL,
                                          lon double precision NOT NULL
);

-- 13. Участки дорог
CREATE TABLE IF NOT EXISTS road_edges (
                                          id          bigserial PRIMARY KEY,
                                          from_node   bigint NOT NULL REFERENCES road_nodes(id),
    to_node     bigint NOT NULL REFERENCES road_nodes(id),
    length_m    double precision NOT NULL,
    shape       jsonb NOT NULL,
    street_name varchar(200),
    is_oneway   boolean NOT NULL DEFAULT false
    );
CREATE INDEX IF NOT EXISTS idx_road_edges_from ON road_edges (from_node);
CREATE INDEX IF NOT EXISTS idx_road_edges_to   ON road_edges (to_node);

-- 14. Настройки
CREATE TABLE IF NOT EXISTS settings (
                                        key         varchar(60) PRIMARY KEY,
    value       numeric(12,2) NOT NULL,
    description varchar(200)
    );

-- 15. Журнал событий системы
CREATE TABLE IF NOT EXISTS events (
                                      id         bigserial PRIMARY KEY,
                                      created_at timestamp(3) NOT NULL DEFAULT now(),
    type       varchar(40)  NOT NULL,
    order_id   bigint REFERENCES orders(id) ON DELETE SET NULL,
    driver_id  bigint,
    client_id  bigint,
    text       varchar(300) NOT NULL
    );
CREATE INDEX IF NOT EXISTS idx_events_created_at ON events (created_at);
