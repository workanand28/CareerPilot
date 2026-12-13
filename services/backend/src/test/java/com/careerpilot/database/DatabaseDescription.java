package com.careerpilot.database;

/** One line of text for each thing in the schema "cp", so that two databases can be compared. */
final class DatabaseDescription {

    /** Left out on purpose: the order of columns, and Flyway's own table. */
    static final String SQL = """
            WITH rel AS (
              SELECT c.*, 'cp.' || c.relname AS name FROM pg_class c
               WHERE c.relnamespace = 'cp'::regnamespace AND c.relname NOT LIKE 'flyway_schema_history%'
            ), described (line) AS (
              SELECT format('schema owner=%s rights=%s', pg_get_userbyid(nspowner), sorted) FROM pg_namespace,
                     LATERAL (SELECT string_agg(a::text, ' ' ORDER BY a::text) sorted FROM unnest(nspacl) a) r
               WHERE nspname = 'cp'
              UNION ALL
              SELECT format('default rights: %s %s %s %s', pg_get_userbyid(defaclrole), defaclnamespace, defaclobjtype,
                            defaclacl) FROM pg_default_acl
              UNION ALL
              SELECT format('%s %s owner=%s security=%s forced=%s options=%s rights=%s', relkind, name,
                            pg_get_userbyid(relowner), relrowsecurity, relforcerowsecurity, reloptions, sorted)
                FROM rel, LATERAL (SELECT string_agg(a::text, ' ' ORDER BY a::text) sorted FROM unnest(relacl) a) r
              UNION ALL
              SELECT format('column %s.%s %s notnull=%s identity=%s generated=%s default=%s rights=%s', name, attname,
                            format_type(atttypid, atttypmod), attnotnull, attidentity, attgenerated,
                            pg_get_expr(adbin, adrelid), sorted)
                FROM rel JOIN pg_attribute ON attrelid = rel.oid AND attnum > 0 AND NOT attisdropped
                LEFT JOIN pg_attrdef ON adrelid = attrelid AND adnum = attnum,
                     LATERAL (SELECT string_agg(a::text, ' ' ORDER BY a::text) sorted FROM unnest(attacl) a) r
               WHERE relkind IN ('r', 'v')
              UNION ALL
              SELECT format('constraint %s %s %s', name, conname, pg_get_constraintdef(con.oid))
                FROM rel JOIN pg_constraint con ON conrelid = rel.oid
              UNION ALL
              SELECT format('index %s', pg_get_indexdef(rel.oid)) FROM rel WHERE relkind = 'i'
              UNION ALL
              SELECT format('view %s %s', name, pg_get_viewdef(rel.oid)) FROM rel WHERE relkind = 'v'
              UNION ALL
              SELECT format('trigger %s enabled=%s', pg_get_triggerdef(t.oid), tgenabled)
                FROM rel JOIN pg_trigger t ON tgrelid = rel.oid AND NOT tgisinternal
              UNION ALL
              SELECT format('policy %s %s %s %s %s using=%s check=%s', tablename, policyname, permissive, roles, cmd,
                            qual, with_check) FROM pg_policies WHERE schemaname = 'cp'
              UNION ALL
              SELECT format('function owner=%s rights=%s %s', pg_get_userbyid(proowner), sorted, pg_get_functiondef(p.oid))
                FROM pg_proc p, LATERAL (SELECT string_agg(a::text, ' ' ORDER BY a::text) sorted FROM unnest(proacl) a) r
               WHERE pronamespace = 'cp'::regnamespace
              UNION ALL
              SELECT format('plan %s', p) FROM cp.plans p
              UNION ALL
              SELECT format('entitlement %s', e) FROM cp.plan_entitlements e
              UNION ALL
              SELECT format('source %s', to_jsonb(s) - 'id' - 'created_at' - 'updated_at') FROM cp.job_sources s
            )
            SELECT line FROM described ORDER BY line
            """;

    private DatabaseDescription() {
    }
}
