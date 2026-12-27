import { createBroker, readConfig } from './service.mjs'
const port = Number(process.env.PORT || 8787)
const host = process.env.LISTEN_HOST || '127.0.0.1'
createBroker(readConfig(process.env)).listen(port,host)
