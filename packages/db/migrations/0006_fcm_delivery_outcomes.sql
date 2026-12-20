-- Existing completed jobs have an unknown outcome; do not infer delivery success.
ALTER TABLE activation_notifications ADD COLUMN outcome TEXT CHECK (outcome IN (
  'accepted', 'device_missing', 'unregistered_removed',
  'unregistered_preserved', 'retryable_failure'
));
