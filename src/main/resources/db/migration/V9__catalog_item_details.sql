-- Registration details of catalog items shown by the item form: identification, weight and volume,
-- references and purchase costs. Weights are in kilograms; percentages range from 0 to 100.
-- cost_price (V8) is the last purchase cost; cost_price_date is when it was recorded.
ALTER TABLE catalog_items
    ADD COLUMN complement varchar(160),
    ADD COLUMN packaging varchar(40),
    ADD COLUMN gross_weight numeric(14,3) CHECK (gross_weight >= 0),
    ADD COLUMN net_weight numeric(14,3) CHECK (net_weight >= 0),
    ADD COLUMN volume_factor numeric(12,4) CHECK (volume_factor > 0),
    ADD COLUMN original_code varchar(60),
    ADD COLUMN manufacturer_code varchar(60),
    ADD COLUMN commission_percent numeric(7,4) CHECK (commission_percent BETWEEN 0 AND 100),
    ADD COLUMN freight_amount numeric(19,4) CHECK (freight_amount >= 0),
    ADD COLUMN supplier_price numeric(19,4) CHECK (supplier_price >= 0),
    ADD COLUMN supplier_price_date date,
    ADD COLUMN cost_price_date date,
    ADD COLUMN cost_factor numeric(12,4) CHECK (cost_factor > 0),
    ADD COLUMN cost_factor_date date;
