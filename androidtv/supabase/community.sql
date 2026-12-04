-- Kumo Community: profiles, posts (with reviews and replies), likes, follows, reports.
-- Run once in the Supabase SQL editor. Safe to run again.

create table if not exists public.profiles (
  id uuid primary key references auth.users on delete cascade,
  username text unique not null check (username ~ '^[A-Za-z0-9_]{3,20}$'),
  avatar text,
  bio text check (char_length(bio) <= 160),
  created_at timestamptz not null default now()
);

create table if not exists public.posts (
  id bigint generated always as identity primary key,
  user_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  body text not null check (char_length(body) between 1 and 500),
  anime_id int,
  anime_title text,
  anime_cover text,
  rating smallint check (rating between 1 and 10),
  spoiler boolean not null default false,
  tags text[] not null default '{}',
  parent_id bigint references public.posts(id) on delete cascade,
  created_at timestamptz not null default now()
);
create index if not exists posts_created on public.posts (created_at desc);
create index if not exists posts_reviews on public.posts (anime_id) where rating is not null;
create index if not exists posts_tags on public.posts using gin (tags);
create index if not exists posts_parent on public.posts (parent_id);
create index if not exists posts_user on public.posts (user_id);

create table if not exists public.likes (
  post_id bigint not null references public.posts(id) on delete cascade,
  user_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  primary key (post_id, user_id)
);

create table if not exists public.follows (
  follower uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  followee uuid not null references public.profiles(id) on delete cascade,
  primary key (follower, followee),
  check (follower <> followee)
);

create table if not exists public.reports (
  id bigint generated always as identity primary key,
  post_id bigint not null references public.posts(id) on delete cascade,
  user_id uuid not null default auth.uid(),
  reason text check (char_length(reason) <= 200),
  created_at timestamptz not null default now()
);

alter table public.profiles enable row level security;
alter table public.posts enable row level security;
alter table public.likes enable row level security;
alter table public.follows enable row level security;
alter table public.reports enable row level security;

-- Signed-in users read everything except reports; each changes only their own rows.
drop policy if exists "read profiles" on public.profiles;
create policy "read profiles" on public.profiles for select to authenticated using (true);
drop policy if exists "own profile" on public.profiles;
create policy "own profile" on public.profiles for insert to authenticated with check (id = auth.uid());
drop policy if exists "edit own profile" on public.profiles;
create policy "edit own profile" on public.profiles for update to authenticated using (id = auth.uid()) with check (id = auth.uid());

drop policy if exists "read posts" on public.posts;
create policy "read posts" on public.posts for select to authenticated using (true);
drop policy if exists "write own posts" on public.posts;
create policy "write own posts" on public.posts for insert to authenticated with check (user_id = auth.uid());
drop policy if exists "delete own posts" on public.posts;
create policy "delete own posts" on public.posts for delete to authenticated using (user_id = auth.uid());

drop policy if exists "read likes" on public.likes;
create policy "read likes" on public.likes for select to authenticated using (true);
drop policy if exists "own likes" on public.likes;
create policy "own likes" on public.likes for insert to authenticated with check (user_id = auth.uid());
drop policy if exists "remove own likes" on public.likes;
create policy "remove own likes" on public.likes for delete to authenticated using (user_id = auth.uid());

drop policy if exists "read follows" on public.follows;
create policy "read follows" on public.follows for select to authenticated using (true);
drop policy if exists "own follows" on public.follows;
create policy "own follows" on public.follows for insert to authenticated with check (follower = auth.uid());
drop policy if exists "remove own follows" on public.follows;
create policy "remove own follows" on public.follows for delete to authenticated using (follower = auth.uid());

drop policy if exists "file reports" on public.reports;
create policy "file reports" on public.reports for insert to authenticated with check (user_id = auth.uid());
