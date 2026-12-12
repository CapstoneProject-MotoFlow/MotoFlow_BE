-- A phone number in one form, however it was typed: "0983.111.222", "0983 111 222", "+84 983111222" -> 0983111222.
-- Used to find a customer by phone and to refuse a second customer with the same number (checked under a lock in
-- CustomerServiceImpl; not a unique index, because numbers already duplicated must not stop this migration).
CREATE FUNCTION phone_key(value text) RETURNS text
    LANGUAGE sql IMMUTABLE PARALLEL SAFE
AS $$
    SELECT regexp_replace(regexp_replace(value, '[^0-9]', '', 'g'), '^(00)?840?([0-9]{9,10})$', '0\2')
$$;
