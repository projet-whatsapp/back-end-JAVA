CREATE TABLE IF NOT EXISTS deleted_messages (
                                                message_id BIGINT PRIMARY KEY,
                                                deleted_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                                                FOREIGN KEY (message_id) REFERENCES messages(id) ON DELETE CASCADE
    );

CREATE TABLE IF NOT EXISTS hidden_messages (
                                               user_id BIGINT NOT NULL,
                                               message_id BIGINT NOT NULL,
                                               PRIMARY KEY (user_id,message_id),
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    FOREIGN KEY (message_id) REFERENCES messages(id) ON DELETE CASCADE
    );