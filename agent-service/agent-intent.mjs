import { Buffer } from 'node:buffer';

const message = process.argv[2];
if (!message?.trim()) {
    console.error('Usage: node agent-intent.mjs "<message>"');
    process.exit(2);
}

try {
    // Encode the JSON here so the shell never has to encode the HTTP body.
    const body = Buffer.from(JSON.stringify({ message }), 'utf8');
    const response = await fetch('http://localhost:8090/api/agent/intent', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body,
    });
    const result = await response.json();
    if (response.ok) {
        console.log(JSON.stringify(result, null, 2));
    } else {
        console.error(`HTTP ${response.status}: ${result.message ?? response.statusText}`);
        process.exitCode = 1;
    }
} catch (error) {
    console.error(`Agent request failed: ${error.message}`);
    process.exitCode = 1;
}
