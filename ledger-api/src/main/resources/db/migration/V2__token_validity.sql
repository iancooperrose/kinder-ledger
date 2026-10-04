-- R-31 / D-62: a token is valid only while it carries the user's current token_version.
-- The version goes up whenever the user's password is set or changed.
alter table app_user add column token_version int not null default 0;
