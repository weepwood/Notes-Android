// Local-only companion to test-github-login.sh. No requests to GitHub or use of real credentials.
import { randomBytes } from 'node:crypto'
import { createServer } from 'node:https'
import { readFileSync, writeFileSync } from 'node:fs'
import { createBroker, readConfig } from '../auth-service/service.mjs'

const tmp = process.argv[2]
const opaque = () => randomBytes(32).toString('base64url')
const config = readConfig({NOTES_AUTH_ORIGIN:'https://auth.test.invalid',
  GITHUB_CLIENT_ID:'synthetic-android-test', GITHUB_CLIENT_SECRET:opaque()})
const active = new Set()
const broker = createBroker(config, async (url, opts)=>{
  const fields = opts.body
  const renew = fields.get('grant_type') === 'refresh_token'
  if (url !== 'https://github.com/login/oauth/access_token' || opts.method !== 'POST' ||
      fields.get('client_secret') !== config.clientSecret || fields.get('client_id') !== config.clientId ||
      (renew ? !active.delete(fields.get('refresh_token')) :
        fields.get('redirect_uri') !== config.origin+'/oauth/callback' || !fields.get('code_verifier') || !fields.get('code'))) {
    return Response.json({error:'invalid'}, {status:400})
  }
  const refresh_token = opaque()
  active.add(refresh_token)
  return Response.json({access_token:opaque(),refresh_token,expires_in:28800,refresh_token_expires_in:15811200})
})
const server = createServer({cert:readFileSync(tmp+'/cert.pem'),key:readFileSync(tmp+'/key.pem')},
  (req,res)=>broker.emit('request',req,res))
server.listen(0,'127.0.0.1',()=>writeFileSync(tmp+'/port',String(server.address().port)))
