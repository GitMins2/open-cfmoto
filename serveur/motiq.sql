-- SPDX-License-Identifier: AGPL-3.0-or-later
-- Motiq : « Mes potes » et « Autour de toi ».
-- À coller une seule fois dans Supabase : SQL Editor, New query, coller, Run. On peut le relancer sans rien perdre.
--
-- Rien n'est lisible directement : les tables sont dans un schéma fermé, et la clé publique de l'appli n'ouvre que les six fonctions du bas.
-- Ce qui est gardé, et combien de temps :
--   potes    : une boîte chiffrée par motard d'une balade. Seul le code de la balade l'ouvre. Effacée 2 heures après la dernière.
--   autour   : pseudo, moto, position arrondie à 500 m environ. Effacée 15 minutes après la dernière.
--   masque   : qui ne veut plus voir qui. Gardé jusqu'à ce que le motard réaffiche tout le monde.
--   signale  : les signalements. Effacés après 30 jours.

create schema if not exists motiq;
revoke all on schema motiq from public;

create table if not exists motiq.potes (
  salon  text not null,
  membre text not null,
  secret bytea not null,
  boite  text not null,
  maj    timestamptz not null default now(),
  primary key (salon, membre)
);
create index if not exists potes_maj on motiq.potes (maj);

create table if not exists motiq.autour (
  id      text primary key,
  secret  bytea not null,
  vu      text not null unique,        -- le nom montré aux autres : il change chaque jour, personne ne peut être suivi d'un jour à l'autre
  pseudo  text not null,
  marque  text not null,
  modele  text not null,
  couleur text not null,
  la      double precision not null,
  lo      double precision not null,
  roule   boolean not null,
  maj     timestamptz not null default now()
);
create index if not exists autour_lieu on motiq.autour (la, lo);
create index if not exists autour_maj on motiq.autour (maj);

create table if not exists motiq.masque (
  par   text not null,
  cible text not null,
  primary key (par, cible)
);
create table if not exists motiq.signale (
  cible text not null,
  par   text not null,
  maj   timestamptz not null default now(),
  primary key (cible, par)
);

alter table motiq.potes   enable row level security;
alter table motiq.autour  enable row level security;
alter table motiq.masque  enable row level security;
alter table motiq.signale enable row level security;

-- L'empreinte d'un identifiant : ce qui reste après l'effacement de la position
create or replace function motiq.trace(p text) returns text language sql immutable set search_path = '' as
$$ select substr(encode(sha256(convert_to('motiq|' || p, 'UTF8')), 'hex'), 1, 32) $$;

-- Un texte écrit par quelqu'un d'autre : des lettres, des chiffres, et rien qui ressemble à une adresse
create or replace function motiq.propre(p text, n int) returns text language sql immutable set search_path = '' as
$$ select btrim(left(btrim(regexp_replace(regexp_replace(coalesce(p, ''), '[^[:alnum:] ''’\-]', ' ', 'g'), '\s+', ' ', 'g')), n)) $$;

create or replace function motiq.refuse(p text) returns void language plpgsql set search_path = '' as
$$ begin raise exception '%', p using errcode = '22023'; end $$;

-- ----- Mes potes : je pose ma boîte, je reçois celles des autres -----
create or replace function public.motiq_potes(p_salon text, p_membre text, p_secret text, p_boite text)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare r jsonb;
begin
  if coalesce(p_salon, '') !~ '^[0-9a-f]{32}$' or coalesce(p_membre, '') !~ '^[0-9a-f]{16}$' or coalesce(p_secret, '') !~ '^[0-9a-f]{32}$'
     or length(coalesce(p_boite, '')) not between 40 and 900 or p_boite !~ '^[A-Za-z0-9+/=]+$' then perform motiq.refuse('demande mal formée'); end if;
  delete from motiq.potes where maj < now() - interval '2 hours';
  if (select count(*) from motiq.potes where salon = p_salon and membre <> p_membre) >= 20 then perform motiq.refuse('balade complète'); end if;
  insert into motiq.potes as t (salon, membre, secret, boite) values (p_salon, p_membre, sha256(convert_to(p_secret, 'UTF8')), p_boite)
    on conflict (salon, membre) do update set boite = excluded.boite, maj = now() where t.secret = excluded.secret;
  select coalesce(jsonb_agg(jsonb_build_object('i', membre, 'b', boite, 'a', extract(epoch from now() - maj)::int) order by membre), '[]'::jsonb)
    into r from motiq.potes where salon = p_salon and membre <> p_membre;
  return r;
end $$;

create or replace function public.motiq_potes_fin(p_salon text, p_membre text, p_secret text)
returns void language sql security definer set search_path = '' as
$$ delete from motiq.potes where salon = p_salon and membre = p_membre and secret = sha256(convert_to(coalesce(p_secret, ''), 'UTF8')) $$;

-- ----- Autour de toi : je me montre, donc je vois -----
create or replace function public.motiq_autour(p_id text, p_secret text, p_pseudo text, p_marque text, p_modele text, p_couleur text, p_la double precision, p_lo double precision, p_roule boolean)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  r jsonb; moi text := motiq.trace(p_id); la0 double precision; lo0 double precision; s bytea := sha256(convert_to(coalesce(p_secret, ''), 'UTF8'));
  jour text := to_char(now() at time zone 'Europe/Paris', 'YYYY-MM-DD');
begin
  if coalesce(p_id, '') !~ '^[0-9a-f]{32}$' or coalesce(p_secret, '') !~ '^[0-9a-f]{32}$' or coalesce(p_couleur, '') !~ '^#[0-9A-Fa-f]{6}$'
     or p_la is null or p_lo is null or not (p_la between -85 and 85) or not (p_lo between -180 and 180) then perform motiq.refuse('demande mal formée'); end if;
  delete from motiq.autour where maj < now() - interval '15 minutes';
  delete from motiq.signale where maj < now() - interval '30 days';
  -- arrondi ici aussi : une position exacte n'est jamais écrite, même si une appli modifiée l'envoie
  la0 := round((p_la / 0.005)::numeric)::double precision * 0.005; lo0 := round((p_lo / 0.005)::numeric)::double precision * 0.005;
  if exists (select 1 from motiq.autour where id = p_id and secret <> s) then perform motiq.refuse('identifiant déjà pris'); end if;
  insert into motiq.autour as t (id, secret, vu, pseudo, marque, modele, couleur, la, lo, roule)
    values (p_id, s, substr(motiq.trace(jour || p_id), 1, 16), coalesce(nullif(motiq.propre(p_pseudo, 20), ''), 'Motard'), motiq.propre(p_marque, 24), motiq.propre(p_modele, 30), p_couleur, la0, lo0, coalesce(p_roule, false))
    on conflict (id) do update set vu = excluded.vu, pseudo = excluded.pseudo, marque = excluded.marque, modele = excluded.modele, couleur = excluded.couleur, la = excluded.la, lo = excluded.lo, roule = excluded.roule, maj = now()
    where t.maj < now() - interval '20 seconds' or t.la <> excluded.la or t.lo <> excluded.lo;
  select coalesce(jsonb_agg(q.o), '[]'::jsonb) into r from (
    select jsonb_build_object('id', a.vu, 'n', a.pseudo, 'b', a.marque, 'm', a.modele, 'c', a.couleur, 'la', a.la, 'lo', a.lo, 'go', a.roule and a.maj > now() - interval '3 minutes', 'at', (extract(epoch from a.maj) * 1000)::bigint) as o
    from motiq.autour a
    where a.id <> p_id and a.la between la0 - 0.3 and la0 + 0.3 and a.lo between lo0 - 0.3 / cos(radians(la0)) and lo0 + 0.3 / cos(radians(la0))
      and not exists (select 1 from motiq.masque m where (m.par = moi and m.cible = motiq.trace(a.id)) or (m.par = motiq.trace(a.id) and m.cible = moi))
      and (select count(*) from motiq.signale g where g.cible = motiq.trace(a.id)) < 3
    order by (a.la - la0) ^ 2 + ((a.lo - lo0) * cos(radians(la0))) ^ 2 limit 40) q;
  return r;
end $$;

create or replace function public.motiq_autour_fin(p_id text, p_secret text)
returns void language sql security definer set search_path = '' as
$$ delete from motiq.autour where id = p_id and secret = sha256(convert_to(coalesce(p_secret, ''), 'UTF8')) $$;

-- Je masque quelqu'un : ni lui ni moi ne nous voyons plus. Sans nom : je réaffiche tout le monde.
create or replace function public.motiq_autour_masque(p_id text, p_secret text, p_vu text)
returns void language plpgsql security definer set search_path = '' as $$
begin
  if not exists (select 1 from motiq.autour where id = p_id and secret = sha256(convert_to(coalesce(p_secret, ''), 'UTF8'))) then return; end if;
  if coalesce(p_vu, '') = '' then delete from motiq.masque where par = motiq.trace(p_id); return; end if;
  if (select count(*) from motiq.masque where par = motiq.trace(p_id)) >= 200 then return; end if;
  insert into motiq.masque (par, cible) select motiq.trace(p_id), motiq.trace(a.id) from motiq.autour a where a.vu = p_vu and a.id <> p_id on conflict do nothing;
end $$;

-- Trois signalements de trois motards différents : plus personne ne voit cette ligne pendant trente jours.
create or replace function public.motiq_autour_signale(p_id text, p_secret text, p_vu text)
returns void language plpgsql security definer set search_path = '' as $$
begin
  if not exists (select 1 from motiq.autour where id = p_id and secret = sha256(convert_to(coalesce(p_secret, ''), 'UTF8'))) then return; end if;
  if (select count(*) from motiq.signale where par = motiq.trace(p_id) and maj > now() - interval '1 day') >= 10 then return; end if;
  insert into motiq.signale (cible, par) select motiq.trace(a.id), motiq.trace(p_id) from motiq.autour a where a.vu = p_vu and a.id <> p_id on conflict do nothing;
  perform public.motiq_autour_masque(p_id, p_secret, p_vu);
end $$;

-- Seules ces six fonctions sont ouvertes, et seulement à la clé publique de l'appli
do $$ declare f text; begin
  foreach f in array array['motiq_potes(text,text,text,text)', 'motiq_potes_fin(text,text,text)', 'motiq_autour(text,text,text,text,text,text,double precision,double precision,boolean)', 'motiq_autour_fin(text,text)', 'motiq_autour_masque(text,text,text)', 'motiq_autour_signale(text,text,text)'] loop
    execute 'revoke all on function public.' || f || ' from public';
    if exists (select 1 from pg_roles where rolname = 'anon') then execute 'grant execute on function public.' || f || ' to anon'; end if;
    if exists (select 1 from pg_roles where rolname = 'authenticated') then execute 'revoke all on function public.' || f || ' from authenticated'; end if;
  end loop;
end $$;
