package com.assistia.security;

import java.io.Serial;
import java.io.Serializable;
import java.security.Principal;

public record IntegrationPrincipal(String name) implements Principal, Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    public IntegrationPrincipal {
        name = "n8n-integration";
    }

    @Override
    public String getName() {
        return name;
    }
}
