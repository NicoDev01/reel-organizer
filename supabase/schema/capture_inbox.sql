-- Capture-Inbox für die Android-App „Reel-Inbox“.
-- Handy (Rolle authenticated) schreibt nur Erfassungs- und Antwort-Spalten,
-- der PC (Secret Key, umgeht RLS) schreibt Status, Ergebnis, Transkript und Claude-Antworten.

-- ---------- Hilfsfunktion: geaendert_am pflegen ----------
create or replace function public.setze_geaendert_am()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  new.geaendert_am := now();
  return new;
end;
$$;

-- ---------- items: ein geteilter Beitrag ----------
create table public.items (
  id                 uuid primary key default gen_random_uuid(),
  owner              uuid not null default auth.uid() references auth.users (id) on delete cascade,
  shortcode          text not null unique,
  url                text not null,
  quelle             text not null default 'instagram'
                     check (quelle in ('instagram', 'youtube', 'x', 'web', 'screenshot')),
  geteilt_am         timestamptz not null default now(),
  absicht            text check (absicht in ('ausprobieren', 'nachbauen', 'lernen', 'echt-pruefen', 'inspiration', 'merken', 'projekt')),
  kategorie_hinweis  text,
  notiz_text         text,
  notiz_geaendert_am timestamptz,
  -- schreibt nur der PC
  status             text not null default 'neu'
                     check (status in ('neu', 'in_arbeit', 'fertig', 'fehler')),
  fehler             text,
  ergebnis           jsonb,
  verarbeitet_am     timestamptz,
  -- Review (schreibt das Handy)
  entscheidung       text check (entscheidung in ('behalten', 'spaeter', 'verwerfen')),
  wert_neu           text check (wert_neu in ('A', 'B', 'C')),
  review_kommentar   text,
  review_am          timestamptz,
  erstellt_am        timestamptz not null default now(),
  geaendert_am       timestamptz not null default now()
);
create index items_owner_idx on public.items (owner);
create index items_status_idx on public.items (status);
create trigger items_geaendert_am before update on public.items
  for each row execute function public.setze_geaendert_am();

-- ---------- sprachnotizen ----------
create table public.sprachnotizen (
  id               uuid primary key default gen_random_uuid(),
  owner            uuid not null default auth.uid() references auth.users (id) on delete cascade,
  item_id          uuid not null references public.items (id) on delete cascade,
  pfad             text not null,          -- Storage: voice/<owner>/<item_id>/<id>.m4a
  dauer_s          integer,
  aufgenommen_am   timestamptz not null default now(),
  -- schreibt nur der PC
  transkript       text,
  transkribiert_am timestamptz
);
create index sprachnotizen_owner_idx on public.sprachnotizen (owner);
create index sprachnotizen_item_idx on public.sprachnotizen (item_id);

-- ---------- sync_auftraege: Knopf "Jetzt übermitteln" ----------
create table public.sync_auftraege (
  id             bigint generated always as identity primary key,
  owner          uuid not null default auth.uid() references auth.users (id) on delete cascade,
  angefordert_am timestamptz not null default now(),
  -- schreibt nur der PC
  status         text not null default 'offen' check (status in ('offen', 'laeuft', 'fertig', 'fehler')),
  gestartet_am   timestamptz,
  beendet_am     timestamptz,
  meldung        text
);
create index sync_auftraege_owner_idx on public.sync_auftraege (owner);

-- ---------- geraete: Lebenszeichen des PC-Diensts ----------
create table public.geraete (
  name            text primary key,        -- z. B. 'pc'
  owner           uuid not null references auth.users (id) on delete cascade,
  zuletzt_gesehen timestamptz not null default now(),
  info            jsonb
);
create index geraete_owner_idx on public.geraete (owner);

-- ---------- Rechte: Supabase-Standard (ALL für anon/authenticated) zurücknehmen ----------
revoke all on public.items, public.sprachnotizen, public.sync_auftraege, public.geraete from anon, authenticated;

grant select, delete on public.items to authenticated;
grant insert (id, shortcode, url, quelle, geteilt_am, absicht, kategorie_hinweis, notiz_text, notiz_geaendert_am,
              entscheidung, wert_neu, review_kommentar, review_am)
  on public.items to authenticated;
grant update (shortcode, url, quelle, geteilt_am, absicht, kategorie_hinweis, notiz_text, notiz_geaendert_am,
              entscheidung, wert_neu, review_kommentar, review_am)
  on public.items to authenticated;

grant select, delete on public.sprachnotizen to authenticated;
grant insert (id, item_id, pfad, dauer_s, aufgenommen_am) on public.sprachnotizen to authenticated;

grant select on public.sync_auftraege to authenticated;
grant insert (angefordert_am) on public.sync_auftraege to authenticated;

grant select on public.geraete to authenticated;

-- ---------- RLS ----------
alter table public.items enable row level security;
alter table public.sprachnotizen enable row level security;
alter table public.sync_auftraege enable row level security;
alter table public.geraete enable row level security;

create policy "items_eigene" on public.items for all to authenticated
  using (owner = (select auth.uid())) with check (owner = (select auth.uid()));

create policy "sprachnotizen_eigene" on public.sprachnotizen for all to authenticated
  using (owner = (select auth.uid()))
  with check (owner = (select auth.uid())
              and exists (select 1 from public.items i where i.id = item_id and i.owner = (select auth.uid())));

create policy "sync_auftraege_eigene" on public.sync_auftraege for all to authenticated
  using (owner = (select auth.uid())) with check (owner = (select auth.uid()));

create policy "geraete_eigene" on public.geraete for select to authenticated
  using (owner = (select auth.uid()));

-- ---------- Realtime: PC hört auf Aufträge, App auf Status/Ergebnis ----------
alter publication supabase_realtime add table public.sync_auftraege, public.items, public.geraete;

-- ---------- Storage: privater Bucket für Sprachnotizen ----------
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('voice', 'voice', false, 10485760,
        array['audio/mp4', 'audio/m4a', 'audio/x-m4a', 'audio/aac', 'audio/mpeg', 'audio/ogg', 'audio/webm']);

create policy "voice_eigene_lesen" on storage.objects for select to authenticated
  using (bucket_id = 'voice' and (storage.foldername(name))[1] = (select auth.uid())::text);
create policy "voice_eigene_hochladen" on storage.objects for insert to authenticated
  with check (bucket_id = 'voice' and (storage.foldername(name))[1] = (select auth.uid())::text);
create policy "voice_eigene_loeschen" on storage.objects for delete to authenticated
  using (bucket_id = 'voice' and (storage.foldername(name))[1] = (select auth.uid())::text);

-- ---------- Migration "items_projekt" (2026-11-26) ----------
-- Projektordner am PC, gegen den der Fund geprüft werden soll (Ordnername unter Desktop/Projekte).
-- Die Liste der Ordner meldet der PC-Dienst in geraete.info.projekte.
alter table public.items add column projekt text check (projekt is null or length(projekt) between 1 and 100);
grant insert (projekt) on public.items to authenticated;
grant update (projekt) on public.items to authenticated;

-- ---------- Migration "videos_bucket" (2026-11-26) ----------
-- Verkleinerte Reels (video_app.mp4) zum Ansehen in der App. Upload nur durch den PC (Secret Key),
-- das Handy liest per signierter URL.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('videos', 'videos', false, 52428800, array['video/mp4']);
create policy "videos_eigene_lesen" on storage.objects for select to authenticated
  using (bucket_id = 'videos' and (storage.foldername(name))[1] = (select auth.uid())::text);

-- ---------- Migration "items_erneut" (2026-11-26) ----------
-- "Erneut versuchen" / "Neu auswerten" aus der App: Handy setzt erneut_am, der Trigger stellt den Eintrag zurück auf "neu".
alter table public.items add column erneut_am timestamptz;
grant update (erneut_am) on public.items to authenticated;

create or replace function public.items_erneut()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if new.erneut_am is not null and new.erneut_am is distinct from old.erneut_am then
    new.status := 'neu';
    new.fehler := null;
  end if;
  return new;
end;
$$;

create trigger items_erneut before update of erneut_am on public.items
  for each row execute function public.items_erneut();

-- ---------- Migration "analyse_modus_und_nachrichten" (2026-12-15) ----------
-- Auswertungs-Modus (beides | audio | video) und Antworten/Projekt-Aufträge pro Beitrag.
alter table public.items
  add column analyse_modus text not null default 'beides'
  check (analyse_modus in ('beides', 'audio', 'video'));
grant insert (analyse_modus) on public.items to authenticated;
grant update (analyse_modus) on public.items to authenticated;

create table public.nachrichten (
  id              uuid primary key default gen_random_uuid(),
  owner           uuid not null default auth.uid() references auth.users (id) on delete cascade,
  item_id         uuid not null references public.items (id) on delete cascade,
  rolle           text not null check (rolle in ('nico', 'claude')),
  modus           text not null default 'rueckfrage'
                  check (modus in ('rueckfrage', 'umsetzen')),
  text            text,
  sprach_pfad     text,
  sprach_dauer_s  integer,
  status          text not null default 'offen'
                  check (status in ('offen', 'in_arbeit', 'fertig', 'fehler')),
  fehler          text,
  ergebnis_meta   jsonb,
  erstellt_am     timestamptz not null default now(),
  geaendert_am    timestamptz not null default now(),
  constraint nachrichten_inhalt_check
    check (rolle = 'claude' or (text is not null and length(trim(text)) > 0) or sprach_pfad is not null)
);
create index nachrichten_owner_idx on public.nachrichten (owner);
create index nachrichten_item_zeit_idx on public.nachrichten (item_id, erstellt_am);
create index nachrichten_offen_idx on public.nachrichten (status)
  where rolle = 'nico' and status in ('offen', 'in_arbeit');
create trigger nachrichten_geaendert_am before update on public.nachrichten
  for each row execute function public.setze_geaendert_am();

revoke all on public.nachrichten from anon, authenticated;
grant select, delete on public.nachrichten to authenticated;
grant insert (id, item_id, rolle, modus, text, sprach_pfad, sprach_dauer_s, erstellt_am)
  on public.nachrichten to authenticated;

alter table public.nachrichten enable row level security;
create policy "nachrichten_lesen" on public.nachrichten for select to authenticated
  using (owner = (select auth.uid()));
create policy "nachrichten_einfuegen" on public.nachrichten for insert to authenticated
  with check (
    owner = (select auth.uid())
    and rolle = 'nico'
    and exists (select 1 from public.items i where i.id = item_id and i.owner = (select auth.uid()))
  );
create policy "nachrichten_loeschen" on public.nachrichten for delete to authenticated
  using (owner = (select auth.uid()));

alter publication supabase_realtime add table public.nachrichten;

-- App darf eigene Videos beim Löschen direkt im Storage entfernen
create policy "videos_eigene_loeschen" on storage.objects for delete to authenticated
  using (bucket_id = 'videos' and (storage.foldername(name))[1] = (select auth.uid())::text);
