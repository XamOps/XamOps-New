package com.xammer.cloud.service.onboarding;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.AwsClientProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.autoscaling.AutoScalingClient;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Filter;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.Reservation;
import software.amazon.awssdk.services.eks.EksClient;
import software.amazon.awssdk.services.eks.model.AddonStatus;
import software.amazon.awssdk.services.eks.model.Cluster;
import software.amazon.awssdk.services.eks.model.Nodegroup;
import software.amazon.awssdk.services.eks.model.ResourceNotFoundException;
import software.amazon.awssdk.services.iam.IamClient;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The live {@link PreflightProbe}: read-only AWS calls through the tenant's own assumed XamOps role
 * ({@link AwsClientProvider}), which carries ReadOnlyAccess. Access denied and transport errors are
 * reported as UNKNOWN; only a definite answer from AWS is PASS or FAIL.
 */
@Component
public class AwsPreflightProbe implements PreflightProbe {

    private static final Logger logger = LoggerFactory.getLogger(AwsPreflightProbe.class);
    private static final String POD_IDENTITY_ADDON = "eks-pod-identity-agent";
    private static final int MAX_NODEGROUPS = 20;

    private final AwsClientProvider clients;

    public AwsPreflightProbe(AwsClientProvider clients) {
        this.clients = clients;
    }

    @Override
    public boolean describeClusterOk(CloudAccount account, String region, String clusterName) {
        try {
            return call("DescribeCluster", () -> cluster(account, region, clusterName) != null);
        } catch (ProbeFailedException notFound) {
            return false;
        }
    }

    @Override
    public String clusterVersion(CloudAccount account, String region, String clusterName) {
        return call("DescribeCluster", () -> cluster(account, region, clusterName).version());
    }

    @Override
    public boolean ec2AndAsgReadOk(CloudAccount account, String region, String clusterName) {
        return call("DescribeInstances", () -> {
            Ec2Client ec2 = clients.getEc2Client(account, region);
            ec2.describeInstances(b -> b.maxResults(5).filters(clusterTag(clusterName)));
            AutoScalingClient asg = clients.getAutoScalingClient(account, region);
            asg.describeAutoScalingGroups(b -> b.maxRecords(1));
            return true;
        });
    }

    @Override
    public IdentityResult detectIdentity(CloudAccount account, String region, String clusterName) {
        return call("DetectIdentity", () -> {
            EksClient eks = clients.getEksClient(account, region);
            try {
                AddonStatus status = eks.describeAddon(b -> b.clusterName(clusterName).addonName(POD_IDENTITY_ADDON))
                        .addon().status();
                if (status == AddonStatus.ACTIVE) {
                    return new IdentityResult("POD_IDENTITY");
                }
            } catch (ResourceNotFoundException absent) {
                // No add-on: fall through to IRSA.
            }
            Cluster cluster = cluster(account, region, clusterName);
            String issuer = cluster.identity() == null || cluster.identity().oidc() == null
                    ? null : cluster.identity().oidc().issuer();
            if (issuer != null && !issuer.isBlank()) {
                String host = issuer.replaceFirst("^https://", "");
                IamClient iam = clients.getIamClient(account);
                boolean registered = iam.listOpenIDConnectProviders().openIDConnectProviderList().stream()
                        .anyMatch(p -> p.arn() != null && p.arn().endsWith("/" + host));
                if (registered) {
                    return new IdentityResult("IRSA");
                }
            }
            return new IdentityResult("NONE");
        });
    }

    @Override
    public boolean hasManagedNodegroupsAndNotAutoMode(CloudAccount account, String region, String clusterName) {
        return call("PF-COMPUTE", () -> {
            Cluster cluster = cluster(account, region, clusterName);
            boolean autoMode = cluster.computeConfig() != null && Boolean.TRUE.equals(cluster.computeConfig().enabled());
            if (autoMode) {
                return false;
            }
            return !clients.getEksClient(account, region)
                    .listNodegroups(b -> b.clusterName(clusterName).maxResults(1)).nodegroups().isEmpty();
        });
    }

    @Override
    public List<NodegroupScaling> describeNodegroups(CloudAccount account, String region, String clusterName) {
        return call("DescribeNodegroup", () -> {
            EksClient eks = clients.getEksClient(account, region);
            List<NodegroupScaling> out = new ArrayList<>();
            for (String name : eks.listNodegroups(b -> b.clusterName(clusterName).maxResults(MAX_NODEGROUPS)).nodegroups()) {
                Nodegroup ng = eks.describeNodegroup(b -> b.clusterName(clusterName).nodegroupName(name)).nodegroup();
                if (ng.scalingConfig() != null) {
                    out.add(new NodegroupScaling(name, ng.scalingConfig().minSize(),
                            ng.scalingConfig().desiredSize(), ng.scalingConfig().maxSize()));
                }
            }
            return out;
        });
    }

    @Override
    public boolean allInstancesHaveHopLimitAtLeastTwo(CloudAccount account, String region, String clusterName) {
        return call("DescribeInstances", () -> {
            Ec2Client ec2 = clients.getEc2Client(account, region);
            DescribeInstancesResponse resp = ec2.describeInstances(b -> b.maxResults(200).filters(
                    clusterTag(clusterName),
                    Filter.builder().name("instance-state-name").values("running").build()));
            for (Reservation r : resp.reservations()) {
                for (Instance i : r.instances()) {
                    Integer hop = i.metadataOptions() == null ? null : i.metadataOptions().httpPutResponseHopLimit();
                    if (hop == null || hop < 2) {
                        return false;
                    }
                }
            }
            return true;
        });
    }

    private Cluster cluster(CloudAccount account, String region, String clusterName) {
        return clients.getEksClient(account, region).describeCluster(b -> b.name(clusterName)).cluster();
    }

    private static Filter clusterTag(String clusterName) {
        return Filter.builder().name("tag:eks:cluster-name").values(clusterName).build();
    }

    /** A missing cluster is a definite FAIL; denied, throttled or unreachable is UNKNOWN. */
    private static <T> T call(String what, Supplier<T> body) {
        try {
            return body.get();
        } catch (ResourceNotFoundException e) {
            throw new ProbeFailedException(what + ": not found");
        } catch (AwsServiceException e) {
            String code = e.awsErrorDetails() == null ? null : e.awsErrorDetails().errorCode();
            boolean denied = e.statusCode() == 403 || (code != null && code.contains("AccessDenied"));
            logger.info("preflight {} unknown: {} ({})", what, code, e.statusCode());
            throw new ProbeUnknownException(what + ": " + code, denied);
        } catch (SdkException e) {
            logger.info("preflight {} unknown: {}", what, e.getClass().getSimpleName());
            throw new ProbeUnknownException(what + ": " + e.getClass().getSimpleName(), false);
        } catch (RuntimeException e) {
            // AwsClientProvider refuses accounts it can't assume into (disconnected, CUR-only).
            logger.info("preflight {} unknown: {}", what, e.getClass().getSimpleName());
            throw new ProbeUnknownException(what + ": " + e.getClass().getSimpleName(), false);
        }
    }
}
