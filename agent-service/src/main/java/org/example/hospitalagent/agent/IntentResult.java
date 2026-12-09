package org.example.hospitalagent.agent;

import com.fasterxml.jackson.databind.JsonNode;

/** LLM 输出的受限意图；业务参数仍由服务端校验。 */
public record IntentResult(String intent, JsonNode parameters, String reply) {}
