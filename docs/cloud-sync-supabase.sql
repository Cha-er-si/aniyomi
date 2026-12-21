-- Cloud Sync Schema for Supabase (PostgreSQL)
-- Run this script in the Supabase SQL Editor for your project.
-- Natural composite keys avoid collisions between devices' local SQLite _id values.

create or replace function public.set_updated_at()
returns trigger
language plpgsql
as $$
begin
    new.updated_at = now();
    return new;
end;
$$;

-- 1. Mangas
create table if not exists public.mangas (
    user_id uuid not null references auth.users(id) on delete cascade,
    source bigint not null,
    url text not null,
    title text not null,
    artist text,
    author text,
    description text,
    genre text[],
    status bigint not null default 0,
    thumbnail_url text,
    favorite boolean not null default false,
    viewer_flags bigint not null default 0,
    chapter_flags bigint not null default 0,
    update_strategy integer not null default 0,
    fetch_interval integer not null default 0,
    date_added bigint not null default 0,
    last_modified_at bigint not null default 0,
    favorite_modified_at bigint,
    version bigint not null default 0,
    memo jsonb not null default '{}'::jsonb,
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    primary key (user_id, source, url)
);

create index if not exists mangas_user_updated_idx
    on public.mangas (user_id, updated_at);

drop trigger if exists trg_mangas_updated_at on public.mangas;
create trigger trg_mangas_updated_at
    before update on public.mangas
    for each row execute function public.set_updated_at();

alter table public.mangas enable row level security;

drop policy if exists "Users manage own mangas" on public.mangas;
create policy "Users manage own mangas"
    on public.mangas
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

-- 2. Chapters
create table if not exists public.chapters (
    user_id uuid not null references auth.users(id) on delete cascade,
    source bigint not null,
    manga_url text not null,
    url text not null,
    name text not null,
    scanlator text,
    read boolean not null default false,
    bookmark boolean not null default false,
    last_page_read bigint not null default 0,
    chapter_number double precision not null default -1,
    source_order bigint not null default 0,
    date_fetch bigint not null default 0,
    date_upload bigint not null default 0,
    last_modified_at bigint not null default 0,
    version bigint not null default 0,
    memo jsonb not null default '{}'::jsonb,
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    primary key (user_id, source, manga_url, url),
    foreign key (user_id, source, manga_url)
        references public.mangas (user_id, source, url)
        on delete cascade
);

create index if not exists chapters_user_updated_idx
    on public.chapters (user_id, updated_at);

drop trigger if exists trg_chapters_updated_at on public.chapters;
create trigger trg_chapters_updated_at
    before update on public.chapters
    for each row execute function public.set_updated_at();

alter table public.chapters enable row level security;

drop policy if exists "Users manage own chapters" on public.chapters;
create policy "Users manage own chapters"
    on public.chapters
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

-- 3. Manga Reading History
create table if not exists public.history (
    user_id uuid not null references auth.users(id) on delete cascade,
    source bigint not null,
    manga_url text not null,
    chapter_url text not null,
    last_read bigint not null default 0,
    time_read bigint not null default 0,
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    primary key (user_id, source, manga_url, chapter_url),
    foreign key (user_id, source, manga_url, chapter_url)
        references public.chapters (user_id, source, manga_url, url)
        on delete cascade
);

create index if not exists history_user_updated_idx
    on public.history (user_id, updated_at);

drop trigger if exists trg_history_updated_at on public.history;
create trigger trg_history_updated_at
    before update on public.history
    for each row execute function public.set_updated_at();

alter table public.history enable row level security;

drop policy if exists "Users manage own history" on public.history;
create policy "Users manage own history"
    on public.history
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

-- 4. Animes
create table if not exists public.animes (
    user_id uuid not null references auth.users(id) on delete cascade,
    source bigint not null,
    url text not null,
    title text not null,
    artist text,
    author text,
    description text,
    genre text[],
    status bigint not null default 0,
    thumbnail_url text,
    background_url text,
    favorite boolean not null default false,
    viewer_flags bigint not null default 0,
    episode_flags bigint not null default 0,
    update_strategy integer not null default 0,
    fetch_interval integer not null default 0,
    fetch_type integer not null default 1,
    season_flags bigint not null default 0,
    season_number double precision not null default -1,
    season_source_order bigint not null default 0,
    date_added bigint not null default 0,
    last_modified_at bigint not null default 0,
    favorite_modified_at bigint,
    version bigint not null default 0,
    memo jsonb not null default '{}'::jsonb,
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    primary key (user_id, source, url)
);

create index if not exists animes_user_updated_idx
    on public.animes (user_id, updated_at);

drop trigger if exists trg_animes_updated_at on public.animes;
create trigger trg_animes_updated_at
    before update on public.animes
    for each row execute function public.set_updated_at();

alter table public.animes enable row level security;

drop policy if exists "Users manage own animes" on public.animes;
create policy "Users manage own animes"
    on public.animes
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

-- 5. Episodes
create table if not exists public.episodes (
    user_id uuid not null references auth.users(id) on delete cascade,
    source bigint not null,
    anime_url text not null,
    url text not null,
    name text not null,
    scanlator text,
    seen boolean not null default false,
    bookmark boolean not null default false,
    last_second_seen bigint not null default 0,
    total_seconds bigint not null default 0,
    episode_number double precision not null default -1,
    source_order bigint not null default 0,
    date_fetch bigint not null default 0,
    date_upload bigint not null default 0,
    summary text,
    preview_url text,
    fillermark boolean not null default false,
    last_modified_at bigint not null default 0,
    version bigint not null default 0,
    memo jsonb not null default '{}'::jsonb,
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    primary key (user_id, source, anime_url, url),
    foreign key (user_id, source, anime_url)
        references public.animes (user_id, source, url)
        on delete cascade
);

create index if not exists episodes_user_updated_idx
    on public.episodes (user_id, updated_at);

drop trigger if exists trg_episodes_updated_at on public.episodes;
create trigger trg_episodes_updated_at
    before update on public.episodes
    for each row execute function public.set_updated_at();

alter table public.episodes enable row level security;

drop policy if exists "Users manage own episodes" on public.episodes;
create policy "Users manage own episodes"
    on public.episodes
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

-- 6. Anime Watch History
create table if not exists public.anime_history (
    user_id uuid not null references auth.users(id) on delete cascade,
    source bigint not null,
    anime_url text not null,
    episode_url text not null,
    last_seen bigint not null default 0,
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    primary key (user_id, source, anime_url, episode_url),
    foreign key (user_id, source, anime_url, episode_url)
        references public.episodes (user_id, source, anime_url, url)
        on delete cascade
);

create index if not exists anime_history_user_updated_idx
    on public.anime_history (user_id, updated_at);

drop trigger if exists trg_anime_history_updated_at on public.anime_history;
create trigger trg_anime_history_updated_at
    before update on public.anime_history
    for each row execute function public.set_updated_at();

alter table public.anime_history enable row level security;

drop policy if exists "Users manage own anime_history" on public.anime_history;
create policy "Users manage own anime_history"
    on public.anime_history
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

-- 7. Manga Categories
create table if not exists public.categories (
    user_id uuid not null references auth.users(id) on delete cascade,
    name text not null,
    sort bigint not null default 0,
    flags bigint not null default 0,
    hidden boolean not null default false,
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    primary key (user_id, name)
);

create index if not exists categories_user_updated_idx
    on public.categories (user_id, updated_at);

drop trigger if exists trg_categories_updated_at on public.categories;
create trigger trg_categories_updated_at
    before update on public.categories
    for each row execute function public.set_updated_at();

alter table public.categories enable row level security;

drop policy if exists "Users manage own categories" on public.categories;
create policy "Users manage own categories"
    on public.categories
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

-- 8. Manga Category Assignments
create table if not exists public.manga_categories (
    user_id uuid not null references auth.users(id) on delete cascade,
    source bigint not null,
    manga_url text not null,
    category_name text not null,
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    primary key (user_id, source, manga_url, category_name),
    foreign key (user_id, source, manga_url)
        references public.mangas (user_id, source, url)
        on delete cascade,
    foreign key (user_id, category_name)
        references public.categories (user_id, name)
        on delete cascade
);

create index if not exists manga_categories_user_updated_idx
    on public.manga_categories (user_id, updated_at);

drop trigger if exists trg_manga_categories_updated_at on public.manga_categories;
create trigger trg_manga_categories_updated_at
    before update on public.manga_categories
    for each row execute function public.set_updated_at();

alter table public.manga_categories enable row level security;

drop policy if exists "Users manage own manga_categories" on public.manga_categories;
create policy "Users manage own manga_categories"
    on public.manga_categories
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

-- 9. Anime Categories
create table if not exists public.anime_categories (
    user_id uuid not null references auth.users(id) on delete cascade,
    name text not null,
    sort bigint not null default 0,
    flags bigint not null default 0,
    hidden boolean not null default false,
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    primary key (user_id, name)
);

create index if not exists anime_categories_user_updated_idx
    on public.anime_categories (user_id, updated_at);

drop trigger if exists trg_anime_categories_updated_at on public.anime_categories;
create trigger trg_anime_categories_updated_at
    before update on public.anime_categories
    for each row execute function public.set_updated_at();

alter table public.anime_categories enable row level security;

drop policy if exists "Users manage own anime_categories" on public.anime_categories;
create policy "Users manage own anime_categories"
    on public.anime_categories
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

-- 10. Anime Category Assignments
create table if not exists public.anime_category_assignments (
    user_id uuid not null references auth.users(id) on delete cascade,
    source bigint not null,
    anime_url text not null,
    category_name text not null,
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    primary key (user_id, source, anime_url, category_name),
    foreign key (user_id, source, anime_url)
        references public.animes (user_id, source, url)
        on delete cascade,
    foreign key (user_id, category_name)
        references public.anime_categories (user_id, name)
        on delete cascade
);

create index if not exists anime_category_assignments_user_updated_idx
    on public.anime_category_assignments (user_id, updated_at);

drop trigger if exists trg_anime_category_assignments_updated_at on public.anime_category_assignments;
create trigger trg_anime_category_assignments_updated_at
    before update on public.anime_category_assignments
    for each row execute function public.set_updated_at();

alter table public.anime_category_assignments enable row level security;

drop policy if exists "Users manage own anime_category_assignments" on public.anime_category_assignments;
create policy "Users manage own anime_category_assignments"
    on public.anime_category_assignments
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

-- 11. User Preferences (non-private, non-app-state settings)
create table if not exists public.user_preferences (
    user_id uuid primary key references auth.users(id) on delete cascade,
    preferences jsonb not null default '{}'::jsonb,
    updated_at timestamptz not null default now()
);

drop trigger if exists trg_user_preferences_updated_at on public.user_preferences;
create trigger trg_user_preferences_updated_at
    before update on public.user_preferences
    for each row execute function public.set_updated_at();

alter table public.user_preferences enable row level security;

drop policy if exists "Users manage own user_preferences" on public.user_preferences;
create policy "Users manage own user_preferences"
    on public.user_preferences
    for all
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);
