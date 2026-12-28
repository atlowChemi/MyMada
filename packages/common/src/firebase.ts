import { getApps, initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { JWT } from 'google-auth-library';

export interface AuthConfig {
  FIREBASE_PROJECT_ID: string;
  FIREBASE_SERVICE_ACCOUNT: string;
}

export function firebaseAuth(config: AuthConfig) {
  let app = getApps().find((candidate) => candidate.name === config.FIREBASE_PROJECT_ID);
  if (!app) {
    const serviceAccount = JSON.parse(config.FIREBASE_SERVICE_ACCOUNT);
    const client = new JWT({
      email: serviceAccount.client_email,
      key: serviceAccount.private_key,
      scopes: ['https://www.googleapis.com/auth/identitytoolkit'],
      // Google's default Node fetch transport fails on live Workers OAuth responses.
      transporterOptions: { fetchImplementation: fetch },
    });
    app = initializeApp(
      {
        projectId: config.FIREBASE_PROJECT_ID,
        credential: {
          getAccessToken: async () => {
            const token = await client.authorize();
            if (!token.access_token || !token.expiry_date)
              throw new Error('OAuth token unavailable');
            return {
              access_token: token.access_token,
              expires_in: Math.floor((token.expiry_date - Date.now()) / 1000),
            };
          },
        },
      },
      config.FIREBASE_PROJECT_ID,
    );
  }
  return getAuth(app);
}
