CREATE TABLE bank_accounts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),

    user_id UUID NOT NULL,
    account_number VARCHAR(20) NOT NULL,

    currency VARCHAR(3) NOT NULL DEFAULT 'EUR',
    balance NUMERIC(19, 2) NOT NULL DEFAULT 0.00,

    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',

    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    version BIGINT NOT NULL DEFAULT 0,

    CONSTRAINT fk_bank_accounts_user
        FOREIGN KEY (user_id)
        REFERENCES users (id)
        ON DELETE RESTRICT,

    CONSTRAINT uk_bank_accounts_account_number
        UNIQUE (account_number),

    CONSTRAINT chk_bank_accounts_account_number
        CHECK (account_number ~ '^[0-9]{20}$'),

    CONSTRAINT chk_bank_accounts_currency
        CHECK (currency = 'EUR'),

    CONSTRAINT chk_bank_accounts_balance
        CHECK (
            balance >= 0
            AND balance <> 'NaN'::NUMERIC
        ),

    CONSTRAINT chk_bank_accounts_status
        CHECK (status IN ('ACTIVE', 'FROZEN', 'CLOSED')),

    CONSTRAINT chk_bank_accounts_version
        CHECK (version >= 0),

    CONSTRAINT chk_bank_accounts_timestamps
        CHECK (updated_at >= created_at)
);

CREATE INDEX idx_bank_accounts_user_id
    ON bank_accounts (user_id);
