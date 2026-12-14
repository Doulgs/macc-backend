ALTER TABLE budget_lines ALTER COLUMN category_id DROP NOT NULL;

CREATE UNIQUE INDEX budget_lines_one_uncategorized_idx
    ON budget_lines (budget_id)
    WHERE category_id IS NULL;
