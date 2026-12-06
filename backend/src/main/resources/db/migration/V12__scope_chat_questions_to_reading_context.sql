ALTER TABLE chat_messages
    ADD COLUMN review_spine_index INTEGER CHECK (review_spine_index > 0),
    ADD COLUMN max_chunk_index INTEGER CHECK (max_chunk_index >= 0);
