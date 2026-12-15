import { readFile } from 'node:fs/promises';
import { validateDispatchConfig } from '../src/dispatch-config.ts';

validateDispatchConfig(
  await readFile(`${import.meta.dirname}/../../../protected-assets/dispatch-v1.json`, 'utf8'),
);
console.log('Protected dispatch configuration is valid');
