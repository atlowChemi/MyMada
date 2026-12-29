import { WorkerEntrypoint } from 'cloudflare:workers';
import type { AlertWake } from '@mymada/common/alerts';
import { recover, type Env } from './index.ts';

export { default } from './index.ts';

export class IncidentWake extends WorkerEntrypoint<Env> implements AlertWake {
  wake() {
    return recover(this.env);
  }
}
