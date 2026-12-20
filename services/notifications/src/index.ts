import type { DeliveryBindings, Notification } from '@mymada/delivery/types';
import { consume } from './consume.ts';

export default {
  queue(batch, env) {
    return consume(batch.messages, env);
  },
} satisfies ExportedHandler<DeliveryBindings, Notification>;
