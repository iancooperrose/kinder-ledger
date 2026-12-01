-- v1.1 Phase 2: CONTRIBUTOR role (D-102), micah and nora (D-89), single-use passwords (D-91, D-99), report prefs (Phase 4).
alter table app_user drop constraint app_user_role_check;
alter table app_user add constraint app_user_role_check check (role in ('ADMIN', 'CONTRIBUTOR', 'READ_ALL', 'READ_OWN'));
update app_user set role = 'CONTRIBUTOR', updated_at = now()
 where username in ('michelle', 'matt', 'aimee', 'kristin', 'laurel') and role = 'READ_ALL';
insert into app_user (username, role, owner_id) values ('micah', 'CONTRIBUTOR', null), ('nora', 'CONTRIBUTOR', null)
    on conflict (username) do nothing;
alter table app_user
    add column email               text,
    add column email_enabled       boolean not null default false,
    add column slack_enabled       boolean not null default false,
    add column password_single_use boolean not null default false,
    add column password_issued_at  timestamptz,
    add constraint app_user_single_use_issued check (not password_single_use or password_issued_at is not null);
-- 1.0 temporary passwords not yet used (and an unchanged ADMIN_INITIAL_PASSWORD) become single-use from the upgrade.
update app_user set password_single_use = true, password_issued_at = now()
 where must_change_password and password_hash is not null;
