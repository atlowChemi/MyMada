import type { Notification, NotificationFailure } from '@mymada/notification-types';
import type { AlertWake, pendingAlerts } from '@mymada/common/alerts';

export interface DeliveryBindings {
  ALERTS?: AlertWake;
  captured?: ReturnType<typeof pendingAlerts>['captured'];
  ENVIRONMENT?: NotificationFailure['environment'];
  NOTIFICATIONS: Pick<Queue<Notification>, 'sendBatch'>;
  DB: D1Database;
  FIREBASE_PROJECT_ID: string;
  FIREBASE_SERVICE_ACCOUNT: string;
  ACTIVATION_KEY?: string;
  RESEND_API_KEY?: string;
  ACTIVATION_LINK_URL?: string;
  ADMIN_INVITATION_LINK_URL?: string;
}
