-- Household tax rules, 09/12: the VAT rate, the provisional PIT rate, the yearly limits and the PIT bands leave
-- pricing_policy (HKD_VAT_RATE, HKD_PIT_PREPAY_RATE) and application.properties (motoflow.tax.years.*). Admin sets
-- them as one set per effective day; Owner only views them. A set is one row; its PIT bands are rows of tax_pit_band.
-- A limit or band applies to revenue strictly above it: the law says "trên 1 tỷ", "trên 3 tỷ đến 50 tỷ".
CREATE TABLE tax_rule_set (
    id                   BIGSERIAL PRIMARY KEY,
    effective_from       DATE NOT NULL UNIQUE,
    vat_rate             NUMERIC(5,2) NOT NULL CHECK (vat_rate >= 0 AND vat_rate <= 100),
    pit_prepay_rate      NUMERIC(5,2) NOT NULL CHECK (pit_prepay_rate >= 0 AND pit_prepay_rate <= 100),
    exempt_limit         BIGINT NOT NULL CHECK (exempt_limit > 0),
    monthly_filing_limit BIGINT NOT NULL CHECK (monthly_filing_limit > 0),
    note                 VARCHAR(255),
    -- NULL only for the sets this migration writes from the law and the configuration.
    set_by               BIGINT REFERENCES user_account(id),
    set_at               TIMESTAMP NOT NULL
);

-- A band has no meaning without its set: replacing a set deletes its bands with it. The first band starts at the set's
-- exempt_limit and the bands go up; the code checks both (MSG385), as a CHECK cannot compare rows.
CREATE TABLE tax_pit_band (
    id            BIGSERIAL PRIMARY KEY,
    rule_set_id   BIGINT NOT NULL REFERENCES tax_rule_set(id) ON DELETE CASCADE,
    revenue_above BIGINT NOT NULL CHECK (revenue_above >= 0),
    rate          NUMERIC(5,2) NOT NULL CHECK (rate > 0 AND rate <= 100),
    -- Also the index of rule_set_id.
    CONSTRAINT ux_tax_pit_band UNIQUE (rule_set_id, revenue_above)
);

-- 1. The 2026 rules (motoflow.tax.years.2026 and the defaults of PricingRules) from 01/01/2026, so that every database
-- has a set in force and the code needs no defaults.
INSERT INTO tax_rule_set (effective_from, vat_rate, pit_prepay_rate, exempt_limit, monthly_filing_limit, note, set_by,
                          set_at)
VALUES (DATE '2026-01-01', 1.00, 0.50, 1000000000, 50000000000, 'Quy định năm 2026 (khởi tạo)', NULL, now());

-- 2. Each day with a VAT or provisional PIT rate in pricing_policy becomes a set: the two rates in force at the end of
-- that day (a rate set "from today" counted for the whole day), the 2026 limits, set by whoever set the day's last rate.
INSERT INTO tax_rule_set (effective_from, vat_rate, pit_prepay_rate, exempt_limit, monthly_filing_limit, note, set_by,
                          set_at)
SELECT d.day,
       coalesce((SELECT p.rate FROM pricing_policy p
                  WHERE p.policy_type = 'HKD_VAT_RATE' AND p.status = 'ACTIVE' AND p.effective_from < d.day + 1
                  ORDER BY p.effective_from DESC, p.id DESC LIMIT 1), 1.00),
       coalesce((SELECT p.rate FROM pricing_policy p
                  WHERE p.policy_type = 'HKD_PIT_PREPAY_RATE' AND p.status = 'ACTIVE' AND p.effective_from < d.day + 1
                  ORDER BY p.effective_from DESC, p.id DESC LIMIT 1), 0.50),
       1000000000, 50000000000, NULL, last.set_by, last.set_at
  FROM (SELECT DISTINCT effective_from::date AS day FROM pricing_policy
         WHERE policy_type IN ('HKD_VAT_RATE', 'HKD_PIT_PREPAY_RATE') AND status = 'ACTIVE') d
 CROSS JOIN LATERAL (SELECT p.set_by, p.set_at FROM pricing_policy p
                      WHERE p.policy_type IN ('HKD_VAT_RATE', 'HKD_PIT_PREPAY_RATE') AND p.status = 'ACTIVE'
                        AND p.effective_from::date = d.day
                      ORDER BY p.effective_from DESC, p.id DESC LIMIT 1) last
    ON CONFLICT (effective_from) DO UPDATE
   SET vat_rate = EXCLUDED.vat_rate, pit_prepay_rate = EXCLUDED.pit_prepay_rate, note = NULL,
       set_by = EXCLUDED.set_by, set_at = EXCLUDED.set_at;

-- 3. The 2026 PIT bands (Luật TNCN Điều 7.2) for every set.
INSERT INTO tax_pit_band (rule_set_id, revenue_above, rate)
SELECT s.id, b.revenue_above, b.rate
  FROM tax_rule_set s
 CROSS JOIN (VALUES (1000000000, 15.00), (3000000000, 17.00), (50000000000, 20.00)) AS b(revenue_above, rate);

-- 4. pricing_policy keeps prices only; the history of the two rates stays in audit_log (HKD_VAT_RATE_SET,
-- HKD_PIT_PREPAY_RATE_SET), as for any version replaced before its day. Both checks were named in V32.
DELETE FROM pricing_policy WHERE policy_type IN ('HKD_VAT_RATE', 'HKD_PIT_PREPAY_RATE');
ALTER TABLE pricing_policy DROP CONSTRAINT pricing_policy_policy_type_check;
ALTER TABLE pricing_policy ADD CONSTRAINT pricing_policy_policy_type_check
    CHECK (policy_type IN ('RETAIL_PRICE', 'MARKUP_RATE', 'DISCOUNT_THRESHOLD', 'MINIMUM_MARGIN', 'EXPIRY_WARNING'));
ALTER TABLE pricing_policy DROP CONSTRAINT ck_pricing_policy_rate_required;
ALTER TABLE pricing_policy ADD CONSTRAINT ck_pricing_policy_rate_required
    CHECK (policy_type NOT IN ('DISCOUNT_THRESHOLD', 'MINIMUM_MARGIN') OR rate IS NOT NULL);
