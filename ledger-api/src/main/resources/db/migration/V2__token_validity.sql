-- R-31: tokens issued before this time are rejected (set when a password is set or changed).
alter table app_user add column tokens_valid_after timestamptz;
