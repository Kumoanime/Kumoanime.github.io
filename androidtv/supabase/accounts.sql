-- Kumo: usernames (unique, also usable to log in) and comments on anime pages.
-- Run once in the Supabase SQL editor (Project > SQL Editor > New query > Run). Safe to run again.

create extension if not exists pgcrypto with schema extensions;

-- Usernames and avatars. Everyone can read them (they appear beside comments); each user edits only their own.
create table if not exists public.profiles (
  id uuid primary key references auth.users on delete cascade,
  username text not null check (username ~ '^[A-Za-z0-9_]{3,20}$'),
  avatar text,
  created_at timestamptz not null default now()
);
alter table public.profiles drop column if exists bio;
-- No two people can have the same username, whatever the capitals.
create unique index if not exists profiles_username_ci on public.profiles (lower(username));

-- Comments on an anime's page. Anyone can read them; signed-in users post and delete their own.
create table if not exists public.comments (
  id bigint generated always as identity primary key,
  anime_id int not null,
  user_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  body text not null check (char_length(body) between 1 and 500),
  spoiler boolean not null default false,
  created_at timestamptz not null default now()
);
create index if not exists comments_anime on public.comments (anime_id, created_at desc);

create table if not exists public.comment_reports (
  id bigint generated always as identity primary key,
  comment_id bigint not null references public.comments(id) on delete cascade,
  user_id uuid not null default auth.uid(),
  reason text check (char_length(reason) <= 200),
  created_at timestamptz not null default now()
);

alter table public.profiles enable row level security;
alter table public.comments enable row level security;
alter table public.comment_reports enable row level security;

drop policy if exists "read profiles" on public.profiles;
create policy "read profiles" on public.profiles for select to anon, authenticated using (true);
drop policy if exists "own profile" on public.profiles;
create policy "own profile" on public.profiles for insert to authenticated with check (id = auth.uid());
drop policy if exists "edit own profile" on public.profiles;
create policy "edit own profile" on public.profiles for update to authenticated using (id = auth.uid()) with check (id = auth.uid());

drop policy if exists "read comments" on public.comments;
create policy "read comments" on public.comments for select to anon, authenticated using (true);
drop policy if exists "write own comments" on public.comments;
create policy "write own comments" on public.comments for insert to authenticated with check (user_id = auth.uid());
drop policy if exists "delete own comments" on public.comments;
create policy "delete own comments" on public.comments for delete to authenticated using (user_id = auth.uid());

drop policy if exists "file reports" on public.comment_reports;
create policy "file reports" on public.comment_reports for insert to authenticated with check (user_id = auth.uid());

-- Log in with a username: returns the account's email only when the password is right,
-- so nobody can look up someone's email from their username. Ten wrong tries lock that
-- username for 15 minutes.
create table if not exists public.login_attempts (
  username text not null,
  at timestamptz not null default now()
);
alter table public.login_attempts enable row level security;

create or replace function public.login_email(name text, pass text)
returns text
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
  found_email text;
begin
  delete from login_attempts where at < now() - interval '15 minutes';
  if (select count(*) from login_attempts where username = lower(name)) >= 10 then
    raise exception 'Too many tries. Wait 15 minutes.';
  end if;
  select u.email into found_email
    from auth.users u join profiles p on p.id = u.id
    where lower(p.username) = lower(name)
      and u.encrypted_password = extensions.crypt(pass, u.encrypted_password);
  if found_email is null then
    insert into login_attempts (username) values (lower(name));
  end if;
  return found_email;
end;
$$;
revoke all on function public.login_email(text, text) from public;
grant execute on function public.login_email(text, text) to anon, authenticated;

-- The earlier Community setup, if it was ever run, is no longer used.
drop table if exists public.likes;
drop table if exists public.follows;
drop table if exists public.reports;
drop table if exists public.posts;
