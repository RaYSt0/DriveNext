begin;

create table if not exists public.cars (
    id bigint generated always as identity primary key,
    make text not null,
    model text not null,
    price_per_day integer not null check (price_per_day > 0),
    transmission text not null,
    fuel text not null,
    seats integer not null check (seats > 0),
    available boolean not null default true,
    unique (make, model)
);

alter table public.cars enable row level security;
grant select on public.cars to authenticated;
drop policy if exists cars_read_available on public.cars;
-- После входа доступны только автомобили, открытые для аренды.
create policy cars_read_available on public.cars
    for select to authenticated using (available);

-- Пустой запрос открывает каталог. Непустой ищет по марке и модели без учёта регистра.
create or replace function public.search_cars(query text)
returns setof public.cars
language sql stable security invoker
set search_path = ''
as $$
    select c.*
    from public.cars c
    where c.available and (
        strpos(lower(c.make || ' ' || c.model), lower(trim(query))) > 0
        or trim(query) = ''
    )
    order by c.id
$$;

revoke execute on function public.search_cars(text) from public, anon;
grant execute on function public.search_cars(text) to authenticated;

insert into public.cars (make, model, price_per_day, transmission, fuel, seats)
values
    ('Kia', 'Rio', 2500, 'Автомат', 'Бензин', 5),
    ('Hyundai', 'Solaris', 2700, 'Автомат', 'Бензин', 5),
    ('Škoda', 'Rapid', 3100, 'Автомат', 'Бензин', 5),
    ('Toyota', 'Camry', 4900, 'Автомат', 'Бензин', 5),
    ('Volkswagen', 'Polo', 2900, 'Автомат', 'Бензин', 5),
    ('Renault', 'Duster', 3800, 'Механика', 'Бензин', 5)
on conflict (make, model) do nothing;

notify pgrst, 'reload schema';
commit;
