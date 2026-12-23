-- Ручное удаление памяти и истории на телефоне — с разрешения админа (владелец, 23.12.2026).
-- Сервер знает только вид запроса: ни текста памяти, ни переписки здесь нет.
CREATE TABLE deletion_requests (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('MEMORY', 'CHAT_HISTORY')),
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELED', 'DONE')),
    created_at TIMESTAMPTZ NOT NULL,
    resolved_at TIMESTAMPTZ,
    resolved_by VARCHAR(128),
    done_at TIMESTAMPTZ
);

CREATE INDEX idx_deletion_requests_status ON deletion_requests(status, created_at DESC);
CREATE INDEX idx_deletion_requests_account ON deletion_requests(account_id, status);
