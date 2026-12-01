package com.example.governance.serviceapi;

/** Canonical relative path; the external prefix is owned by the server. */
public final class ServicePath {
    private ServicePath() {}

    public static String require(String path) {
        if (path == null || path.length() > 180 ||
                !path.matches("[a-z0-9]+(?:-[a-z0-9]+)*(?:/[a-z0-9]+(?:-[a-z0-9]+)*)*")) {
            throw new IllegalArgumentException("Invalid service path");
        }
        return path;
    }
}
