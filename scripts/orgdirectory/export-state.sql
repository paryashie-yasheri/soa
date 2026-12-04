-- Run with psql -XqAt -v ON_ERROR_STOP=1 -v schema=... against the legacy database.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path TO :"schema";
SET LOCAL TIME ZONE 'UTC';

SELECT jsonb_build_object(
    'reports', COALESCE((
        SELECT jsonb_object_agg(id, jsonb_build_object(
            'id', id, 'idempotencyKey', idempotency_key, 'requestHash', trim(request_hash),
            'cacheKey', trim(cache_key), 'sourceRevision', source_revision, 'requestJson', request_json,
            'snapshotJson', snapshot_json, 'state', status, 'servedFromCache', served_from_cache,
            'createdAt', created_at, 'attempts', attempts, 'resultJson', result_json,
            'csvKey', csv_key, 'pdfKey', pdf_key, 'error', last_error,
            'runAfter', run_after, 'leaseOwner', lease_owner, 'leaseUntil', lease_until
        )) FROM payroll_reports
    ), '{}'),
    'requestKeys', COALESCE((
        SELECT jsonb_object_agg(idempotency_key, jsonb_build_object(
            'requestHash', trim(request_hash), 'reportId', report_id
        )) FROM report_request_keys
    ), '{}'),
    'cache', COALESCE((
        SELECT jsonb_object_agg(trim(c.cache_key), jsonb_build_object(
            'reportId', r.id, 'expiresAt', c.expires_at
        ))
        FROM report_cache c JOIN LATERAL (
            SELECT id FROM payroll_reports
            WHERE csv_key = c.csv_key AND pdf_key = c.pdf_key AND status = 'COMPLETED'
            ORDER BY served_from_cache, created_at, id LIMIT 1
        ) r ON true
        WHERE c.expires_at > CURRENT_TIMESTAMP
    ), '{}'),
    'documents', COALESCE((
        SELECT jsonb_object_agg(id, jsonb_build_object(
            'id', id, 'reportId', report_id, 'state', status, 'externalReference', external_reference,
            'createdAt', created_at, 'updatedAt', updated_at
        )) FROM documents
    ), '{}'),
    'events', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
            'documentId', document_id, 'type', event_type, 'payload', COALESCE(payload, ''), 'at', created_at
        ) ORDER BY id) FROM document_events
    ), '[]')
);
COMMIT;
