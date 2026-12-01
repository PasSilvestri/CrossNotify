ALTER TABLE channels ADD COLUMN init_retry_nonce_hash TEXT;
ALTER TABLE subscribers ADD COLUMN init_retry_nonce_hash TEXT;
