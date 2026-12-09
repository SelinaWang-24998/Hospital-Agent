import { Buffer } from 'node:buffer';

// UTF-8 is encoded by Node; the optional JWT stays out of command-line arguments.
const message = process.argv[2];
if (!message?.trim()) {
    console.error('Usage: node agent-chat.mjs "<message>"');
    process.exit(2);
}
try {
    const headers = { 'Content-Type': 'application/json' };
    if (process.env.AGENT_PATIENT_TOKEN?.trim()) {
        headers.Authorization = `Bearer ${process.env.AGENT_PATIENT_TOKEN.trim()}`;
    }
    const response = await fetch('http://localhost:8090/api/agent/chat', {
        method: 'POST', headers,
        body: Buffer.from(JSON.stringify({ message }), 'utf8'),
    });
    const result = await response.json();
    if (response.ok) console.log(JSON.stringify(result, null, 2));
    else {
        console.error(`HTTP ${response.status}: ${result.message ?? response.statusText}`);
        process.exitCode = 1;
    }
} catch (error) {
    console.error(`Agent request failed: ${error.message}`);
    process.exitCode = 1;
}
