-- Tax details and sale discount of catalog items, edited by the item form.
-- CST codes follow the NF-e layout; percentages range from 0 to 100 except the ST markup (MVA).
-- discount_percent and discount_amount are the discount granted on base_price, kept in step by the form.
ALTER TABLE catalog_items
    ADD COLUMN discount_percent numeric(7,4) CHECK (discount_percent BETWEEN 0 AND 100),
    ADD COLUMN discount_amount numeric(19,4) CHECK (discount_amount >= 0),
    ADD COLUMN icms_cst varchar(2) CHECK (icms_cst ~ '^[0-9]{2}$'),
    ADD COLUMN icms_base_reduction numeric(7,4) CHECK (icms_base_reduction BETWEEN 0 AND 100),
    ADD COLUMN ipi_cst varchar(2) CHECK (ipi_cst ~ '^[0-9]{2}$'),
    ADD COLUMN ipi_framework_code varchar(3) CHECK (ipi_framework_code ~ '^[0-9]{3}$'),
    ADD COLUMN pis_cst varchar(2) CHECK (pis_cst ~ '^[0-9]{2}$'),
    ADD COLUMN cofins_cst varchar(2) CHECK (cofins_cst ~ '^[0-9]{2}$'),
    ADD COLUMN icms_st boolean NOT NULL DEFAULT false,
    ADD COLUMN icms_st_markup numeric(8,4) CHECK (icms_st_markup BETWEEN 0 AND 1000),
    ADD COLUMN icms_st_rate numeric(7,4) CHECK (icms_st_rate BETWEEN 0 AND 100),
    ADD COLUMN fcp_st_rate numeric(7,4) CHECK (fcp_st_rate BETWEEN 0 AND 100),
    ADD COLUMN tax_class_code varchar(6) CHECK (tax_class_code ~ '^[0-9]{6}$'),
    ADD COLUMN cbs_rate numeric(7,4) CHECK (cbs_rate BETWEEN 0 AND 100),
    ADD COLUMN ibs_rate numeric(7,4) CHECK (ibs_rate BETWEEN 0 AND 100);
