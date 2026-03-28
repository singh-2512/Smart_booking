package com.smartbooking.worker;

import com.smartbooking.config.WorkerProcess;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Name of this worker instance, written into leases ({@code outbox_events.leased_by}) so an
 * operator can see which task holds a row. Host name (the ECS task or container id) plus a
 * random suffix, so two processes on one host never share an identity.
 */
@Component
@WorkerProcess
public class WorkerIdentity {

    private final String id;

    public WorkerIdentity() {
        this.id = hostName() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public String id() {
        return id;
    }

    private static String hostName() {
        try {
            String name = InetAddress.getLocalHost().getHostName();
            return name.length() > 60 ? name.substring(0, 60) : name;
        } catch (UnknownHostException e) {
            return "worker";
        }
    }
}
