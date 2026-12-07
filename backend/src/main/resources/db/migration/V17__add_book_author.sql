ALTER TABLE books ADD COLUMN author VARCHAR(255);

COMMENT ON COLUMN books.author IS 'Display author from EPUB dc:creator metadata; NULL when absent or unreadable';
