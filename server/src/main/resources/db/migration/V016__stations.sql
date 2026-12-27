-- Колонки, которые человек сам подключил к своему аккаунту (владелец, 27.12.2026).
-- Здесь только модель колонки и хеш её номера: ни адреса дома, ни разговоров сервер не хранит.
CREATE TABLE stations (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    code_hash BYTEA NOT NULL UNIQUE,
    name VARCHAR(60) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('INVITED', 'CONNECTED', 'REMOVED')),
    requires_pair BOOLEAN NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    code_expires_at TIMESTAMPTZ NOT NULL,
    device_hash BYTEA,
    connected_at TIMESTAMPTZ,
    removed_at TIMESTAMPTZ,
    CHECK (status <> 'CONNECTED' OR (device_hash IS NOT NULL AND connected_at IS NOT NULL))
);

CREATE INDEX idx_stations_account ON stations(account_id, status);
CREATE UNIQUE INDEX uq_stations_connected_device ON stations(device_hash) WHERE status = 'CONNECTED';

-- Ключ колонки живёт, пока у аккаунта есть привязанные наушники, но не привязан к одной паре:
-- иначе колонка отключалась бы при каждой смене телефона.
ALTER TABLE api_tokens ADD COLUMN requires_pair BOOLEAN NOT NULL DEFAULT FALSE;
