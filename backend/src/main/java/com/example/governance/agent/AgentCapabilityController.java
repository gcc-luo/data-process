package com.example.governance.agent;

import com.example.governance.agent.runtime.DynamicChatModelFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** Reports optional AI Copilot capabilities derived from configured models. */
@RestController
@RequestMapping("/api/agent")
public class AgentCapabilityController {

    private final DynamicChatModelFactory modelFactory;

    public AgentCapabilityController(DynamicChatModelFactory modelFactory) {
        this.modelFactory = modelFactory;
    }

    @GetMapping("/capabilities")
    public Map<String, Object> capabilities() {
        boolean visionEnabled = modelFactory.visionAvailable();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("visionEnabled", visionEnabled);
        body.put("visionModelName", visionEnabled ? modelFactory.defaultVisionModelName() : null);
        return body;
    }
}
