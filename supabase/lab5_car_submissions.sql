begin;

-- Анкета владельца хранится отдельно от каталога с тарифами и бронированиями.
create table if not exists public.car_submissions (
    id uuid primary key,
    owner_id uuid not null default auth.uid() references auth.users(id) on delete cascade,
    address text not null check (char_length(btrim(address)) between 1 and 300),
    production_year integer not null check (
        production_year between 1886 and extract(year from current_date)::integer + 1
    ),
    make text not null check (char_length(btrim(make)) between 1 and 80),
    model text not null check (char_length(btrim(model)) between 1 and 80),
    transmission text not null check (transmission in ('AUTOMATIC', 'MANUAL', 'CVT', 'ROBOTIC')),
    mileage integer not null check (mileage >= 0),
    description text not null check (char_length(btrim(description)) between 1 and 2000),
    photo_paths text[] not null check (cardinality(photo_paths) between 1 and 5),
    status text not null default 'approved' check (status = 'approved'),
    created_at timestamptz not null default now()
);

alter table public.car_submissions enable row level security;
revoke all on public.car_submissions from anon, authenticated;
grant select on public.car_submissions to authenticated;
grant insert (id, address, production_year, make, model, transmission, mileage, description, photo_paths)
    on public.car_submissions to authenticated;

drop policy if exists car_submissions_read_own on public.car_submissions;
create policy car_submissions_read_own on public.car_submissions
    for select to authenticated using (owner_id = auth.uid());

drop policy if exists car_submissions_insert_own on public.car_submissions;
create policy car_submissions_insert_own on public.car_submissions
    for insert to authenticated with check (
        owner_id = auth.uid()
        and array_position(photo_paths, null) is null
        and not exists (
            select 1 from unnest(photo_paths) as paths(path)
            where path !~ ('^' || auth.uid()::text || '/' || id::text || '/[1-5]\.jpg$')
        )
    );

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('car-submission-photos', 'car-submission-photos', false, 10485760, array['image/jpeg'])
on conflict (id) do update
set public = false, file_size_limit = excluded.file_size_limit, allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists car_submission_photos_read_own on storage.objects;
create policy car_submission_photos_read_own on storage.objects
    for select to authenticated using (
        bucket_id = 'car-submission-photos' and (storage.foldername(name))[1] = auth.uid()::text
    );

drop policy if exists car_submission_photos_insert_own on storage.objects;
create policy car_submission_photos_insert_own on storage.objects
    for insert to authenticated with check (
        bucket_id = 'car-submission-photos'
        and name ~ ('^' || auth.uid()::text || '/[0-9a-f-]{36}/[1-5]\.jpg$')
    );

drop policy if exists car_submission_photos_update_own on storage.objects;
create policy car_submission_photos_update_own on storage.objects
    for update to authenticated using (
        bucket_id = 'car-submission-photos' and (storage.foldername(name))[1] = auth.uid()::text
    ) with check (
        bucket_id = 'car-submission-photos'
        and name ~ ('^' || auth.uid()::text || '/[0-9a-f-]{36}/[1-5]\.jpg$')
    );

notify pgrst, 'reload schema';
commit;
