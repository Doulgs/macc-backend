-- Object key of the catalog item picture in the private object storage bucket.
ALTER TABLE catalog_items
    ADD COLUMN image_key varchar(255) CHECK (image_key ~ '^catalog-items/[0-9a-f/-]+\.(webp|png|jpg)$');
