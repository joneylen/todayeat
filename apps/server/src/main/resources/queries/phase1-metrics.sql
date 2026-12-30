-- Bind UTC cohort start, exclusive cohort end, and exclusive observation end.
WITH bounds AS (
    SELECT CAST(? AS DATETIME(3)) AS cohort_start, CAST(? AS DATETIME(3)) AS cohort_end,
           CAST(? AS DATETIME(3)) AS observe_end
),
cohort AS (
    SELECT e.flow_id
    FROM metric_event e CROSS JOIN bounds b
    WHERE e.event_kind='UPLOAD_START' AND e.reason=''
      AND e.created_at>=b.cohort_start AND e.created_at<b.cohort_end AND e.created_at<b.observe_end
),
events AS (
    SELECT e.flow_id, e.event_kind, e.reason
    FROM metric_event e JOIN cohort c ON c.flow_id=e.flow_id CROSS JOIN bounds b
    WHERE e.created_at<b.observe_end
),
totals AS (
    SELECT event_kind, COUNT(DISTINCT flow_id) AS flows FROM events GROUP BY event_kind
),
reasons AS (
    SELECT event_kind, reason, COUNT(DISTINCT flow_id) AS flows
    FROM events WHERE reason<>'' GROUP BY event_kind, reason
),
metrics AS (
    SELECT 'RECIPE_DISPLAY' AS metric, 'RECIPE_SHOWN' AS numerator, 'UPLOAD_START' AS denominator
    UNION ALL SELECT 'LIST_CONFIRMATION', 'CONFIRM', 'LIST_SHOWN'
    UNION ALL SELECT 'RECIPE_SAVE', 'SAVED', 'RECIPE_SHOWN'
    UNION ALL SELECT 'RECOGNITION_FAILURE', 'STAGE_FAIL_RECOGNIZE', 'RECOGNIZE_START'
    UNION ALL SELECT 'GENERATION_FAILURE', 'STAGE_FAIL_GENERATE', 'GENERATE_START'
    UNION ALL SELECT 'QUOTA_BLOCK', 'BLOCKED', 'CALL_REQUEST'
),
counts AS (
    SELECT m.metric, '' AS reason, COALESCE(n.flows, 0) AS numerator, COALESCE(d.flows, 0) AS denominator
    FROM metrics m LEFT JOIN totals n ON n.event_kind=m.numerator LEFT JOIN totals d ON d.event_kind=m.denominator
    UNION ALL
    SELECT m.metric, r.reason, r.flows, COALESCE(d.flows, 0)
    FROM metrics m JOIN reasons r ON r.event_kind=m.numerator LEFT JOIN totals d ON d.event_kind=m.denominator
)
SELECT metric, reason, numerator, denominator, numerator / NULLIF(denominator, 0) AS rate
FROM counts ORDER BY metric, reason
