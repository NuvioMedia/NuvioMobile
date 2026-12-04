-- The snapshot RPC returns SETOF library_items and includes these columns automatically.
BEGIN;

ALTER TABLE public.library_items
    ADD COLUMN imdb_id text,
    ADD COLUMN tmdb_id integer,
    ADD COLUMN media_category text;

ALTER TABLE public.library_item_events
    ADD COLUMN imdb_id text,
    ADD COLUMN tmdb_id integer,
    ADD COLUMN media_category text;

CREATE OR REPLACE FUNCTION public.record_library_item_delta_event()
 RETURNS trigger
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path = pg_catalog, public, auth, extensions, pg_temp
AS $function$
begin
    if tg_op = 'DELETE' then
        if not exists (
            select 1
            from auth.users
            where id = old.user_id
        ) then
            return old;
        end if;

        insert into public.library_item_events (
            user_id,
            profile_id,
            operation,
            content_id,
            content_type,
            name,
            poster,
            poster_shape,
            background,
            logo,
            description,
            release_info,
            imdb_rating,
            genres,
            addon_base_url,
            added_at,
            native_status,
            imdb_id,
            tmdb_id,
            media_category
        ) values (
            old.user_id,
            old.profile_id,
            'delete',
            old.content_id,
            old.content_type,
            coalesce(old.name, ''),
            old.poster,
            coalesce(old.poster_shape, 'POSTER'),
            old.background,
            old.logo,
            old.description,
            old.release_info,
            old.imdb_rating,
            coalesce(old.genres, '{}'::text[]),
            old.addon_base_url,
            coalesce(old.added_at, 0),
            old.native_status,
            old.imdb_id,
            old.tmdb_id,
            old.media_category
        );
        return old;
    end if;

    insert into public.library_item_events (
        user_id,
        profile_id,
        operation,
        content_id,
        content_type,
        name,
        poster,
        poster_shape,
        background,
        logo,
        description,
        release_info,
        imdb_rating,
        genres,
        addon_base_url,
        added_at,
        native_status,
        imdb_id,
        tmdb_id,
        media_category
    ) values (
        new.user_id,
        new.profile_id,
        'upsert',
        new.content_id,
        new.content_type,
        coalesce(new.name, ''),
        new.poster,
        coalesce(new.poster_shape, 'POSTER'),
        new.background,
        new.logo,
        new.description,
        new.release_info,
        new.imdb_rating,
        coalesce(new.genres, '{}'::text[]),
        new.addon_base_url,
        coalesce(new.added_at, 0),
        new.native_status,
        new.imdb_id,
        new.tmdb_id,
        new.media_category
    );
    return new;
end;
$function$;

CREATE OR REPLACE FUNCTION public.sync_push_library_items(p_items jsonb, p_profile_id integer DEFAULT 1, p_origin_client_id text DEFAULT NULL::text)
 RETURNS void
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path = pg_catalog, public, auth, extensions, pg_temp
AS $function$
declare
    v_user_id uuid := public.get_sync_owner();
begin
    if p_profile_id is null or p_profile_id < 1 or p_profile_id > 6 then
        raise exception 'Invalid profile id';
    end if;

    perform public.sync_set_origin_client_id(p_origin_client_id);

    with normalized as (
        select
            e.ordinality,
            (e.item->>'content_id')::text as content_id,
            (e.item->>'content_type')::text as content_type,
            coalesce((e.item->>'name')::text, '') as name,
            (e.item->>'poster')::text as poster,
            coalesce((e.item->>'poster_shape')::text, 'POSTER') as poster_shape,
            (e.item->>'background')::text as background,
            nullif(btrim(e.item->>'logo'), '') as logo,
            (e.item->>'description')::text as description,
            (e.item->>'release_info')::text as release_info,
            nullif(e.item->>'imdb_rating', '')::real as imdb_rating,
            case
                when jsonb_typeof(e.item->'genres') = 'array'
                    then array(select jsonb_array_elements_text(e.item->'genres'))
                else '{}'::text[]
            end as genres,
            (e.item->>'addon_base_url')::text as addon_base_url,
            coalesce(nullif(e.item->>'added_at', '')::bigint, 0) as added_at,
            e.item->>'native_status' as native_status,
            nullif(btrim(e.item->>'imdb_id'), '') as imdb_id,
            nullif(e.item->>'tmdb_id', '')::integer as tmdb_id,
            nullif(btrim(e.item->>'media_category'), '') as media_category
        from jsonb_array_elements(coalesce(p_items, '[]'::jsonb))
            with ordinality as e(item, ordinality)
        where btrim(coalesce(e.item->>'content_id', '')) <> ''
          and btrim(coalesce(e.item->>'content_type', '')) <> ''
    ), deduplicated as (
        select distinct on (content_id, content_type)
            content_id,
            content_type,
            name,
            poster,
            poster_shape,
            background,
            logo,
            description,
            release_info,
            imdb_rating,
            genres,
            addon_base_url,
            added_at,
            native_status,
            imdb_id,
            tmdb_id,
            media_category
        from normalized
        order by content_id, content_type, ordinality desc
    )
    insert into public.library_items (
        user_id,
        profile_id,
        content_id,
        content_type,
        name,
        poster,
        poster_shape,
        background,
        logo,
        description,
        release_info,
        imdb_rating,
        genres,
        addon_base_url,
        added_at,
        native_status,
        imdb_id,
        tmdb_id,
        media_category
    )
    select
        v_user_id,
        p_profile_id,
        d.content_id,
        d.content_type,
        d.name,
        d.poster,
        d.poster_shape,
        d.background,
        d.logo,
        d.description,
        d.release_info,
        d.imdb_rating,
        d.genres,
        d.addon_base_url,
        d.added_at,
        d.native_status,
        d.imdb_id,
        d.tmdb_id,
        d.media_category
    from deduplicated d
    on conflict on constraint library_items_user_id_content_id_content_type_profile_id_key
    do update set
        name = excluded.name,
        poster = excluded.poster,
        poster_shape = excluded.poster_shape,
        background = excluded.background,
        logo = coalesce(excluded.logo, library_items.logo),
        description = excluded.description,
        release_info = excluded.release_info,
        imdb_rating = excluded.imdb_rating,
        genres = excluded.genres,
        addon_base_url = excluded.addon_base_url,
        added_at = excluded.added_at,
        native_status = coalesce(excluded.native_status, library_items.native_status),
        imdb_id = coalesce(excluded.imdb_id, library_items.imdb_id),
        tmdb_id = coalesce(excluded.tmdb_id, library_items.tmdb_id),
        media_category = coalesce(excluded.media_category, library_items.media_category),
        updated_at = now()
    where library_items.name is distinct from excluded.name
       or library_items.poster is distinct from excluded.poster
       or library_items.poster_shape is distinct from excluded.poster_shape
       or library_items.background is distinct from excluded.background
       or library_items.logo is distinct from coalesce(excluded.logo, library_items.logo)
       or library_items.description is distinct from excluded.description
       or library_items.release_info is distinct from excluded.release_info
       or library_items.imdb_rating is distinct from excluded.imdb_rating
       or library_items.genres is distinct from excluded.genres
       or library_items.addon_base_url is distinct from excluded.addon_base_url
       or library_items.added_at is distinct from excluded.added_at
       or library_items.imdb_id is distinct from coalesce(excluded.imdb_id, library_items.imdb_id)
       or library_items.tmdb_id is distinct from coalesce(excluded.tmdb_id, library_items.tmdb_id)
       or library_items.media_category is distinct from coalesce(excluded.media_category, library_items.media_category)
       or library_items.native_status is distinct from coalesce(excluded.native_status, library_items.native_status);
end;
$function$;

DROP FUNCTION IF EXISTS public.sync_pull_library_delta(integer, bigint, integer);

CREATE FUNCTION public.sync_pull_library_delta(
    p_profile_id integer DEFAULT 1,
    p_since_event_id bigint DEFAULT 0,
    p_limit integer DEFAULT 1000
)
RETURNS TABLE (
    event_id bigint,
    operation text,
    content_id text,
    content_type text,
    name text,
    poster text,
    poster_shape text,
    background text,
    description text,
    release_info text,
    imdb_rating real,
    genres text[],
    addon_base_url text,
    added_at bigint,
    logo text,
    native_status text,
    imdb_id text,
    tmdb_id integer,
    media_category text
)
LANGUAGE sql
SECURITY DEFINER
SET search_path = pg_catalog, public, auth, extensions, pg_temp
AS $function$
    select
        e.event_id,
        e.operation,
        e.content_id,
        e.content_type,
        e.name,
        e.poster,
        e.poster_shape,
        e.background,
        e.description,
        e.release_info,
        e.imdb_rating,
        e.genres,
        e.addon_base_url,
        e.added_at,
        e.logo,
        e.native_status,
        e.imdb_id,
        e.tmdb_id,
        e.media_category
    from public.library_item_events e
    where e.user_id = public.get_sync_owner()
      and e.profile_id = p_profile_id
      and e.event_id > greatest(coalesce(p_since_event_id, 0), 0)
    order by e.event_id asc
    limit least(greatest(coalesce(p_limit, 1000), 1), 1000);
$function$;

REVOKE ALL ON FUNCTION public.sync_pull_library_delta(integer, bigint, integer) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.sync_pull_library_delta(integer, bigint, integer) TO authenticated, service_role;

NOTIFY pgrst, 'reload schema';

COMMIT;
