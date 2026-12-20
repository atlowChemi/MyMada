import type { DeliveryBindings } from './bindings.ts';
import type { Notification } from '@mymada/notification-types';
import { consume } from './consume.ts';

export default {
  queue(batch, env) {
    return consume(batch.messages, env);
  },
} satisfies ExportedHandler<DeliveryBindings, Notification>;
