// Official TypeScript SDKs over HTTP. Usage: node typescript_client.mjs URL v1|v2; token in SCOUTRO_TOKEN,
// MCP_NODE_MODULES names the node_modules with @modelcontextprotocol/sdk (1.x) and @modelcontextprotocol/client (2.x).
// GPL-2.0-or-later.
import {createRequire} from 'node:module';
import {pathToFileURL} from 'node:url';

const [url, generation] = process.argv.slice(2);
const require = createRequire(process.env.MCP_NODE_MODULES + '/resolve.cjs');
const load = name => import(pathToFileURL(require.resolve(name)).href);

async function session(Client, Transport, options) {
  let protocol = null;
  const transport = new Transport(new URL(url), {
    requestInit: {headers: {Authorization: 'Bearer ' + process.env.SCOUTRO_TOKEN}},
    fetch: (input, init) => {
      protocol = new Headers(init?.headers).get('mcp-protocol-version') ?? protocol;
      return fetch(input, init);
    },
  });
  const client = new Client({name: 'scoutro-mcp-smoke', version: '1'}, options);
  await client.connect(transport);
  const tools = await client.listTools();
  const result = await client.callTool({name: 'scoutro_search', arguments: {q: 'Java', collection: 'mcpa'}});
  const wrong = await client.callTool({name: 'scoutro_search', arguments: {q: 'Java', collection: 'mcpb'}});
  await client.close();
  console.log(JSON.stringify({protocol, tools: tools.tools.map(t => t.name), text: result.content[0].text, isError: !!result.isError,
    foreign: wrong.content[0].text, foreignIsError: !!wrong.isError}));
}

if (generation === 'v1') {
  const {Client} = await load('@modelcontextprotocol/sdk/client/index.js');
  const {StreamableHTTPClientTransport} = await load('@modelcontextprotocol/sdk/client/streamableHttp.js');
  await session(Client, StreamableHTTPClientTransport, {});
} else {
  const {Client, StreamableHTTPClientTransport} = await load('@modelcontextprotocol/client');
  await session(Client, StreamableHTTPClientTransport, {versionNegotiation: {mode: 'auto'}});
  await session(Client, StreamableHTTPClientTransport, {versionNegotiation: {mode: 'legacy'}});
}
