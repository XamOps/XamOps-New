package com.xammer.cloud.service.pricing;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every query the Waste page prices with, run through {@link PriceSelector} on the Price List's own
 * answers, recorded live on 2026-12-29 in N. Virginia, Mumbai, Hyderabad and Ireland.
 *
 * <p>The expected prices were read from the same recordings by a separate script (not this code), and
 * the us-east-1 ones agree with AWS's published list prices: gp3 $0.08/GB-month, io2 IOPS
 * $0.065/$0.0455/$0.03185, m7i.xlarge $0.2016/hour, an Application Load Balancer $0.0225/hour, a Network
 * Firewall endpoint $0.395/hour, an interface VPC endpoint $0.01/hour, a Transit Gateway attachment $0.05/hour.
 * Elsewhere they differ: in Hyderabad the firewall endpoint is $0.535/hour, in Mumbai the VPC endpoint is
 * $0.013/hour and the attachment $0.07/hour.
 */
class AwsPriceQueriesLiveDataTest {

    private static FixturePriceListSource source;

    @BeforeAll
    static void load() {
        source = new FixturePriceListSource();
    }

    private static PriceQuery rds(String region, String instanceClass, String engine, String licence, boolean multiAz,
                                  String storageType) {
        return AwsPriceQueries.rdsInstance(region, instanceClass, engine, licence, multiAz, storageType).orElseThrow();
    }

    private static Arguments c(String region, String name, Function<String, PriceQuery> query, String expected) {
        return Arguments.of(region, name, query, expected);
    }

    static Stream<Arguments> cases() {
        return Stream.of(
                c("us-east-1", "ebs gp2", r -> AwsPriceQueries.ebsStorage(r, "gp2").orElseThrow(), "0.1"),
                c("us-east-1", "ebs gp3", r -> AwsPriceQueries.ebsStorage(r, "gp3").orElseThrow(), "0.08"),
                c("us-east-1", "ebs io1", r -> AwsPriceQueries.ebsStorage(r, "io1").orElseThrow(), "0.125"),
                c("us-east-1", "ebs io2", r -> AwsPriceQueries.ebsStorage(r, "io2").orElseThrow(), "0.125"),
                c("us-east-1", "ebs st1", r -> AwsPriceQueries.ebsStorage(r, "st1").orElseThrow(), "0.045"),
                c("us-east-1", "ebs sc1", r -> AwsPriceQueries.ebsStorage(r, "sc1").orElseThrow(), "0.015"),
                c("us-east-1", "ebs standard", r -> AwsPriceQueries.ebsStorage(r, "standard").orElseThrow(), "0.05"),
                c("us-east-1", "iops piops", r -> AwsPriceQueries.ebsIo1Iops(r), "0.065"),
                c("us-east-1", "iops gp3", r -> AwsPriceQueries.ebsGp3Iops(r), "0.005"),
                c("us-east-1", "iops io2", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.FIRST), "0.065"),
                c("us-east-1", "iops io2.tier2", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.SECOND), "0.0455"),
                c("us-east-1", "iops io2.tier3", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.THIRD), "0.03185"),
                c("us-east-1", "gp3 tput", r -> AwsPriceQueries.ebsGp3Throughput(r), "40.96"),
                c("us-east-1", "snap", r -> AwsPriceQueries.ebsSnapshot(r, false), "0.05"),
                c("us-east-1", "snap archive", r -> AwsPriceQueries.ebsSnapshot(r, true), "0.0125"),
                c("us-east-1", "ec2 m7i.xlarge linux", r -> AwsPriceQueries.ec2Instance(r, "m7i.xlarge", "Linux", "NA", null), "0.2016"),
                c("us-east-1", "ec2 t3.medium windows LI", r -> AwsPriceQueries.ec2Instance(r, "t3.medium", "Windows", "NA", "No License required"), "0.06"),
                c("us-east-1", "ec2 t3.medium windows (no licence filter)", r -> AwsPriceQueries.ec2Instance(r, "t3.medium", "Windows", "NA", null), "AMBIGUOUS"),
                c("us-east-1", "ipv4 idle", r -> AwsPriceQueries.publicIpv4Idle(r), "0.005"),
                c("us-east-1", "nat", r -> AwsPriceQueries.natGateway(r), "0.045"),
                c("us-east-1", "elb LoadBalancing:Application", r -> AwsPriceQueries.loadBalancer(r, "application").orElseThrow(), "0.0225"),
                c("us-east-1", "elb LoadBalancing:Network", r -> AwsPriceQueries.loadBalancer(r, "network").orElseThrow(), "0.0225"),
                c("us-east-1", "elb LoadBalancing:Gateway", r -> AwsPriceQueries.loadBalancer(r, "gateway").orElseThrow(), "0.0125"),
                c("us-east-1", "elb LoadBalancing", r -> AwsPriceQueries.loadBalancer(r, "classic").orElseThrow(), "0.025"),
                c("us-east-1", "eks", r -> AwsPriceQueries.eksCluster(r), "0.1"),
                c("us-east-1", "elasticache r6g.large Redis", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "redis").orElseThrow(), "0.206"),
                c("us-east-1", "elasticache r6g.large Valkey", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "valkey").orElseThrow(), "0.1648"),
                c("us-east-1", "elasticache r6g.large Memcached", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "memcached").orElseThrow(), "0.206"),
                c("us-east-1", "rds mysql m5.large single", r -> rds(r, "db.m5.large", "mysql", "general-public-license", false, "gp2"), "0.171"),
                c("us-east-1", "rds mysql m5.large multi", r -> rds(r, "db.m5.large", "mysql", "general-public-license", true, "gp2"), "0.342"),
                c("us-east-1", "rds postgres m5.large single", r -> rds(r, "db.m5.large", "postgres", "postgresql-license", false, "gp3"), "0.178"),
                c("us-east-1", "rds postgres m5.large multi", r -> rds(r, "db.m5.large", "postgres", "postgresql-license", true, "gp3"), "0.356"),
                c("us-east-1", "rds aurora-pg r6g.large", r -> rds(r, "db.r6g.large", "aurora-postgresql", "postgresql-license", true, "aurora"), "0.26"),
                c("us-east-1", "rds aurora-pg r6g.large iopt", r -> rds(r, "db.r6g.large", "aurora-postgresql", "postgresql-license", false, "aurora-iopt1"), "0.338"),
                c("us-east-1", "rds sqlserver-se LI single", r -> rds(r, "db.m5.large", "sqlserver-se", "license-included", false, "gp3"), "0.977"),
                c("us-east-1", "rds sqlserver-se LI multi", r -> rds(r, "db.m5.large", "sqlserver-se", "license-included", true, "gp3"), "1.954"),
                c("us-east-1", "rds sqlserver-ex LI single", r -> rds(r, "db.m5.large", "sqlserver-ex", "license-included", false, "gp3"), "NOT_FOUND"),
                c("us-east-1", "rds oracle-ee BYOL single", r -> rds(r, "db.m5.large", "oracle-ee", "bring-your-own-license", false, "gp3"), "0.171"),
                c("us-east-1", "rds oracle-se2 LI single", r -> rds(r, "db.m5.large", "oracle-se2", "license-included", false, "gp3"), "0.438"),
                c("us-east-1", "rds oracle-se2 BYOL multi", r -> rds(r, "db.m5.large", "oracle-se2-cdb", "bring-your-own-license", true, "gp3"), "0.342"),
                c("us-east-1", "efs", r -> AwsPriceQueries.efsStandard(r), "0.3"),
                c("us-east-1", "ddb", r -> AwsPriceQueries.dynamoDbStorage(r), "0:0|25:0.25"),
                c("us-east-1", "ecr", r -> AwsPriceQueries.ecrStorage(r), "0.1"),
                c("us-east-1", "kinesis shard", r -> AwsPriceQueries.kinesisShard(r), "0.015"),
                c("us-east-1", "kinesis od stream", r -> AwsPriceQueries.kinesisOnDemandStream(r), "0.04"),
                c("us-east-1", "cw logs", r -> AwsPriceQueries.cloudWatchLogsStorage(r), "0.03"),
                c("us-east-1", "s3 std", r -> AwsPriceQueries.s3Storage(r, false), "0:0.023|51200:0.022|512000:0.021"),
                c("us-east-1", "s3 ia", r -> AwsPriceQueries.s3Storage(r, true), "0.0125"),
                c("ap-south-1", "ebs gp2", r -> AwsPriceQueries.ebsStorage(r, "gp2").orElseThrow(), "0.114"),
                c("ap-south-1", "ebs gp3", r -> AwsPriceQueries.ebsStorage(r, "gp3").orElseThrow(), "0.0912"),
                c("ap-south-1", "ebs io1", r -> AwsPriceQueries.ebsStorage(r, "io1").orElseThrow(), "0.131"),
                c("ap-south-1", "ebs io2", r -> AwsPriceQueries.ebsStorage(r, "io2").orElseThrow(), "0.131"),
                c("ap-south-1", "ebs st1", r -> AwsPriceQueries.ebsStorage(r, "st1").orElseThrow(), "0.051"),
                c("ap-south-1", "ebs sc1", r -> AwsPriceQueries.ebsStorage(r, "sc1").orElseThrow(), "0.0174"),
                c("ap-south-1", "ebs standard", r -> AwsPriceQueries.ebsStorage(r, "standard").orElseThrow(), "0.08"),
                c("ap-south-1", "iops piops", r -> AwsPriceQueries.ebsIo1Iops(r), "0.068"),
                c("ap-south-1", "iops gp3", r -> AwsPriceQueries.ebsGp3Iops(r), "0.0057"),
                c("ap-south-1", "iops io2", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.FIRST), "0.068"),
                c("ap-south-1", "iops io2.tier2", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.SECOND), "0.0476"),
                c("ap-south-1", "iops io2.tier3", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.THIRD), "0.03332"),
                c("ap-south-1", "gp3 tput", r -> AwsPriceQueries.ebsGp3Throughput(r), "46.6944"),
                c("ap-south-1", "snap", r -> AwsPriceQueries.ebsSnapshot(r, false), "0.05"),
                c("ap-south-1", "snap archive", r -> AwsPriceQueries.ebsSnapshot(r, true), "0.0125"),
                c("ap-south-1", "ec2 m7i.xlarge linux", r -> AwsPriceQueries.ec2Instance(r, "m7i.xlarge", "Linux", "NA", null), "0.2121"),
                c("ap-south-1", "ec2 t3.medium windows LI", r -> AwsPriceQueries.ec2Instance(r, "t3.medium", "Windows", "NA", "No License required"), "0.0632"),
                c("ap-south-1", "ec2 t3.medium windows (no licence filter)", r -> AwsPriceQueries.ec2Instance(r, "t3.medium", "Windows", "NA", null), "AMBIGUOUS"),
                c("ap-south-1", "ipv4 idle", r -> AwsPriceQueries.publicIpv4Idle(r), "0.005"),
                c("ap-south-1", "nat", r -> AwsPriceQueries.natGateway(r), "0.056"),
                c("ap-south-1", "elb LoadBalancing:Application", r -> AwsPriceQueries.loadBalancer(r, "application").orElseThrow(), "0.0239"),
                c("ap-south-1", "elb LoadBalancing:Network", r -> AwsPriceQueries.loadBalancer(r, "network").orElseThrow(), "0.0239"),
                c("ap-south-1", "elb LoadBalancing:Gateway", r -> AwsPriceQueries.loadBalancer(r, "gateway").orElseThrow(), "0.0133"),
                c("ap-south-1", "elb LoadBalancing", r -> AwsPriceQueries.loadBalancer(r, "classic").orElseThrow(), "0.0266"),
                c("ap-south-1", "eks", r -> AwsPriceQueries.eksCluster(r), "0.1"),
                c("ap-south-1", "elasticache r6g.large Redis", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "redis").orElseThrow(), "0.211"),
                c("ap-south-1", "elasticache r6g.large Valkey", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "valkey").orElseThrow(), "0.1688"),
                c("ap-south-1", "elasticache r6g.large Memcached", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "memcached").orElseThrow(), "0.211"),
                c("ap-south-1", "rds mysql m5.large single", r -> rds(r, "db.m5.large", "mysql", "general-public-license", false, "gp2"), "0.241"),
                c("ap-south-1", "rds mysql m5.large multi", r -> rds(r, "db.m5.large", "mysql", "general-public-license", true, "gp2"), "0.482"),
                c("ap-south-1", "rds postgres m5.large single", r -> rds(r, "db.m5.large", "postgres", "postgresql-license", false, "gp3"), "0.253"),
                c("ap-south-1", "rds postgres m5.large multi", r -> rds(r, "db.m5.large", "postgres", "postgresql-license", true, "gp3"), "0.506"),
                c("ap-south-1", "rds aurora-pg r6g.large", r -> rds(r, "db.r6g.large", "aurora-postgresql", "postgresql-license", true, "aurora"), "0.295"),
                c("ap-south-1", "rds aurora-pg r6g.large iopt", r -> rds(r, "db.r6g.large", "aurora-postgresql", "postgresql-license", false, "aurora-iopt1"), "0.384"),
                c("ap-south-1", "rds sqlserver-se LI single", r -> rds(r, "db.m5.large", "sqlserver-se", "license-included", false, "gp3"), "1.078"),
                c("ap-south-1", "rds sqlserver-se LI multi", r -> rds(r, "db.m5.large", "sqlserver-se", "license-included", true, "gp3"), "2.156"),
                c("ap-south-1", "rds sqlserver-ex LI single", r -> rds(r, "db.m5.large", "sqlserver-ex", "license-included", false, "gp3"), "NOT_FOUND"),
                c("ap-south-1", "rds oracle-ee BYOL single", r -> rds(r, "db.m5.large", "oracle-ee", "bring-your-own-license", false, "gp3"), "0.241"),
                c("ap-south-1", "rds oracle-se2 LI single", r -> rds(r, "db.m5.large", "oracle-se2", "license-included", false, "gp3"), "0.509"),
                c("ap-south-1", "rds oracle-se2 BYOL multi", r -> rds(r, "db.m5.large", "oracle-se2-cdb", "bring-your-own-license", true, "gp3"), "0.482"),
                c("ap-south-1", "efs", r -> AwsPriceQueries.efsStandard(r), "0.33"),
                c("ap-south-1", "ddb", r -> AwsPriceQueries.dynamoDbStorage(r), "0:0|25:0.285"),
                c("ap-south-1", "ecr", r -> AwsPriceQueries.ecrStorage(r), "0.1"),
                c("ap-south-1", "kinesis shard", r -> AwsPriceQueries.kinesisShard(r), "0.0175"),
                c("ap-south-1", "kinesis od stream", r -> AwsPriceQueries.kinesisOnDemandStream(r), "0.0517"),
                c("ap-south-1", "cw logs", r -> AwsPriceQueries.cloudWatchLogsStorage(r), "0.03"),
                c("ap-south-1", "s3 std", r -> AwsPriceQueries.s3Storage(r, false), "0:0.025|51200:0.024|512000:0.023"),
                c("ap-south-1", "s3 ia", r -> AwsPriceQueries.s3Storage(r, true), "0.0138"),
                c("ap-south-2", "ebs gp2", r -> AwsPriceQueries.ebsStorage(r, "gp2").orElseThrow(), "0.114"),
                c("ap-south-2", "ebs gp3", r -> AwsPriceQueries.ebsStorage(r, "gp3").orElseThrow(), "0.0912"),
                c("ap-south-2", "ebs io1", r -> AwsPriceQueries.ebsStorage(r, "io1").orElseThrow(), "0.131"),
                c("ap-south-2", "ebs io2", r -> AwsPriceQueries.ebsStorage(r, "io2").orElseThrow(), "0.131"),
                c("ap-south-2", "ebs st1", r -> AwsPriceQueries.ebsStorage(r, "st1").orElseThrow(), "0.051"),
                c("ap-south-2", "ebs sc1", r -> AwsPriceQueries.ebsStorage(r, "sc1").orElseThrow(), "0.0174"),
                c("ap-south-2", "ebs standard", r -> AwsPriceQueries.ebsStorage(r, "standard").orElseThrow(), "0.08"),
                c("ap-south-2", "iops piops", r -> AwsPriceQueries.ebsIo1Iops(r), "0.068"),
                c("ap-south-2", "iops gp3", r -> AwsPriceQueries.ebsGp3Iops(r), "0.0057"),
                c("ap-south-2", "iops io2", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.FIRST), "0.068"),
                c("ap-south-2", "iops io2.tier2", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.SECOND), "0.0476"),
                c("ap-south-2", "iops io2.tier3", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.THIRD), "0.0333"),
                c("ap-south-2", "gp3 tput", r -> AwsPriceQueries.ebsGp3Throughput(r), "46.6944"),
                c("ap-south-2", "snap", r -> AwsPriceQueries.ebsSnapshot(r, false), "0.05"),
                c("ap-south-2", "snap archive", r -> AwsPriceQueries.ebsSnapshot(r, true), "0.0125"),
                c("ap-south-2", "ec2 m7i.xlarge linux", r -> AwsPriceQueries.ec2Instance(r, "m7i.xlarge", "Linux", "NA", null), "0.2121"),
                c("ap-south-2", "ec2 t3.medium windows LI", r -> AwsPriceQueries.ec2Instance(r, "t3.medium", "Windows", "NA", "No License required"), "0.0632"),
                c("ap-south-2", "ec2 t3.medium windows (no licence filter)", r -> AwsPriceQueries.ec2Instance(r, "t3.medium", "Windows", "NA", null), "AMBIGUOUS"),
                c("ap-south-2", "ipv4 idle", r -> AwsPriceQueries.publicIpv4Idle(r), "0.005"),
                c("ap-south-2", "nat", r -> AwsPriceQueries.natGateway(r), "0.056"),
                c("ap-south-2", "elb LoadBalancing:Application", r -> AwsPriceQueries.loadBalancer(r, "application").orElseThrow(), "0.0239"),
                c("ap-south-2", "elb LoadBalancing:Network", r -> AwsPriceQueries.loadBalancer(r, "network").orElseThrow(), "0.0239"),
                c("ap-south-2", "elb LoadBalancing:Gateway", r -> AwsPriceQueries.loadBalancer(r, "gateway").orElseThrow(), "0.0133"),
                c("ap-south-2", "elb LoadBalancing", r -> AwsPriceQueries.loadBalancer(r, "classic").orElseThrow(), "0.0266"),
                c("ap-south-2", "eks", r -> AwsPriceQueries.eksCluster(r), "0.1"),
                c("ap-south-2", "elasticache r6g.large Redis", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "redis").orElseThrow(), "0.211"),
                c("ap-south-2", "elasticache r6g.large Valkey", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "valkey").orElseThrow(), "0.1688"),
                c("ap-south-2", "elasticache r6g.large Memcached", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "memcached").orElseThrow(), "0.211"),
                c("ap-south-2", "rds mysql m5.large single", r -> rds(r, "db.m5.large", "mysql", "general-public-license", false, "gp2"), "0.253"),
                c("ap-south-2", "rds mysql m5.large multi", r -> rds(r, "db.m5.large", "mysql", "general-public-license", true, "gp2"), "0.506"),
                c("ap-south-2", "rds postgres m5.large single", r -> rds(r, "db.m5.large", "postgres", "postgresql-license", false, "gp3"), "0.253"),
                c("ap-south-2", "rds postgres m5.large multi", r -> rds(r, "db.m5.large", "postgres", "postgresql-license", true, "gp3"), "0.506"),
                c("ap-south-2", "rds aurora-pg r6g.large", r -> rds(r, "db.r6g.large", "aurora-postgresql", "postgresql-license", true, "aurora"), "0.294"),
                c("ap-south-2", "rds aurora-pg r6g.large iopt", r -> rds(r, "db.r6g.large", "aurora-postgresql", "postgresql-license", false, "aurora-iopt1"), "0.382"),
                c("ap-south-2", "rds sqlserver-se LI single", r -> rds(r, "db.m5.large", "sqlserver-se", "license-included", false, "gp3"), "1.078"),
                c("ap-south-2", "rds sqlserver-se LI multi", r -> rds(r, "db.m5.large", "sqlserver-se", "license-included", true, "gp3"), "2.156"),
                c("ap-south-2", "rds sqlserver-ex LI single", r -> rds(r, "db.m5.large", "sqlserver-ex", "license-included", false, "gp3"), "NOT_FOUND"),
                c("ap-south-2", "rds oracle-ee BYOL single", r -> rds(r, "db.m5.large", "oracle-ee", "bring-your-own-license", false, "gp3"), "0.241"),
                c("ap-south-2", "rds oracle-se2 LI single", r -> rds(r, "db.m5.large", "oracle-se2", "license-included", false, "gp3"), "0.509"),
                c("ap-south-2", "rds oracle-se2 BYOL multi", r -> rds(r, "db.m5.large", "oracle-se2-cdb", "bring-your-own-license", true, "gp3"), "0.482"),
                c("ap-south-2", "efs", r -> AwsPriceQueries.efsStandard(r), "0.33"),
                c("ap-south-2", "ddb", r -> AwsPriceQueries.dynamoDbStorage(r), "0:0|25:0.285"),
                c("ap-south-2", "ecr", r -> AwsPriceQueries.ecrStorage(r), "0.1"),
                c("ap-south-2", "kinesis shard", r -> AwsPriceQueries.kinesisShard(r), "0.0175"),
                c("ap-south-2", "kinesis od stream", r -> AwsPriceQueries.kinesisOnDemandStream(r), "0.0517"),
                c("ap-south-2", "cw logs", r -> AwsPriceQueries.cloudWatchLogsStorage(r), "0.03"),
                c("ap-south-2", "s3 std", r -> AwsPriceQueries.s3Storage(r, false), "0:0.025|51200:0.024|512000:0.023"),
                c("ap-south-2", "s3 ia", r -> AwsPriceQueries.s3Storage(r, true), "0.0138"),
                c("eu-west-1", "ebs gp2", r -> AwsPriceQueries.ebsStorage(r, "gp2").orElseThrow(), "0.11"),
                c("eu-west-1", "ebs gp3", r -> AwsPriceQueries.ebsStorage(r, "gp3").orElseThrow(), "0.088"),
                c("eu-west-1", "ebs io1", r -> AwsPriceQueries.ebsStorage(r, "io1").orElseThrow(), "0.138"),
                c("eu-west-1", "ebs io2", r -> AwsPriceQueries.ebsStorage(r, "io2").orElseThrow(), "0.138"),
                c("eu-west-1", "ebs st1", r -> AwsPriceQueries.ebsStorage(r, "st1").orElseThrow(), "0.05"),
                c("eu-west-1", "ebs sc1", r -> AwsPriceQueries.ebsStorage(r, "sc1").orElseThrow(), "0.0168"),
                c("eu-west-1", "ebs standard", r -> AwsPriceQueries.ebsStorage(r, "standard").orElseThrow(), "0.055"),
                c("eu-west-1", "iops piops", r -> AwsPriceQueries.ebsIo1Iops(r), "0.072"),
                c("eu-west-1", "iops gp3", r -> AwsPriceQueries.ebsGp3Iops(r), "0.0055"),
                c("eu-west-1", "iops io2", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.FIRST), "0.072"),
                c("eu-west-1", "iops io2.tier2", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.SECOND), "0.0504"),
                c("eu-west-1", "iops io2.tier3", r -> AwsPriceQueries.ebsIo2Iops(r, AwsPriceQueries.Io2IopsTier.THIRD), "0.03528"),
                c("eu-west-1", "gp3 tput", r -> AwsPriceQueries.ebsGp3Throughput(r), "45.056"),
                c("eu-west-1", "snap", r -> AwsPriceQueries.ebsSnapshot(r, false), "0.05"),
                c("eu-west-1", "snap archive", r -> AwsPriceQueries.ebsSnapshot(r, true), "0.0125"),
                c("eu-west-1", "ec2 m7i.xlarge linux", r -> AwsPriceQueries.ec2Instance(r, "m7i.xlarge", "Linux", "NA", null), "0.2247"),
                c("eu-west-1", "ec2 t3.medium windows LI", r -> AwsPriceQueries.ec2Instance(r, "t3.medium", "Windows", "NA", "No License required"), "0.064"),
                c("eu-west-1", "ec2 t3.medium windows (no licence filter)", r -> AwsPriceQueries.ec2Instance(r, "t3.medium", "Windows", "NA", null), "AMBIGUOUS"),
                c("eu-west-1", "ipv4 idle", r -> AwsPriceQueries.publicIpv4Idle(r), "0.005"),
                c("eu-west-1", "nat", r -> AwsPriceQueries.natGateway(r), "0.048"),
                c("eu-west-1", "elb LoadBalancing:Application", r -> AwsPriceQueries.loadBalancer(r, "application").orElseThrow(), "0.0252"),
                c("eu-west-1", "elb LoadBalancing:Network", r -> AwsPriceQueries.loadBalancer(r, "network").orElseThrow(), "0.0252"),
                c("eu-west-1", "elb LoadBalancing:Gateway", r -> AwsPriceQueries.loadBalancer(r, "gateway").orElseThrow(), "0.014"),
                c("eu-west-1", "elb LoadBalancing", r -> AwsPriceQueries.loadBalancer(r, "classic").orElseThrow(), "0.028"),
                c("eu-west-1", "eks", r -> AwsPriceQueries.eksCluster(r), "0.1"),
                c("eu-west-1", "elasticache r6g.large Redis", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "redis").orElseThrow(), "0.229"),
                c("eu-west-1", "elasticache r6g.large Valkey", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "valkey").orElseThrow(), "0.1832"),
                c("eu-west-1", "elasticache r6g.large Memcached", r -> AwsPriceQueries.elastiCacheNode(r, "cache.r6g.large", "memcached").orElseThrow(), "0.229"),
                c("eu-west-1", "rds mysql m5.large single", r -> rds(r, "db.m5.large", "mysql", "general-public-license", false, "gp2"), "0.189"),
                c("eu-west-1", "rds mysql m5.large multi", r -> rds(r, "db.m5.large", "mysql", "general-public-license", true, "gp2"), "0.378"),
                c("eu-west-1", "rds postgres m5.large single", r -> rds(r, "db.m5.large", "postgres", "postgresql-license", false, "gp3"), "0.197"),
                c("eu-west-1", "rds postgres m5.large multi", r -> rds(r, "db.m5.large", "postgres", "postgresql-license", true, "gp3"), "0.394"),
                c("eu-west-1", "rds aurora-pg r6g.large", r -> rds(r, "db.r6g.large", "aurora-postgresql", "postgresql-license", true, "aurora"), "0.286"),
                c("eu-west-1", "rds aurora-pg r6g.large iopt", r -> rds(r, "db.r6g.large", "aurora-postgresql", "postgresql-license", false, "aurora-iopt1"), "0.372"),
                c("eu-west-1", "rds sqlserver-se LI single", r -> rds(r, "db.m5.large", "sqlserver-se", "license-included", false, "gp3"), "0.996"),
                c("eu-west-1", "rds sqlserver-se LI multi", r -> rds(r, "db.m5.large", "sqlserver-se", "license-included", true, "gp3"), "1.992"),
                c("eu-west-1", "rds sqlserver-ex LI single", r -> rds(r, "db.m5.large", "sqlserver-ex", "license-included", false, "gp3"), "NOT_FOUND"),
                c("eu-west-1", "rds oracle-ee BYOL single", r -> rds(r, "db.m5.large", "oracle-ee", "bring-your-own-license", false, "gp3"), "0.189"),
                c("eu-west-1", "rds oracle-se2 LI single", r -> rds(r, "db.m5.large", "oracle-se2", "license-included", false, "gp3"), "0.491"),
                c("eu-west-1", "rds oracle-se2 BYOL multi", r -> rds(r, "db.m5.large", "oracle-se2-cdb", "bring-your-own-license", true, "gp3"), "0.378"),
                c("eu-west-1", "efs", r -> AwsPriceQueries.efsStandard(r), "0.33"),
                c("eu-west-1", "ddb", r -> AwsPriceQueries.dynamoDbStorage(r), "0:0|25:0.283"),
                c("eu-west-1", "ecr", r -> AwsPriceQueries.ecrStorage(r), "0.1"),
                c("eu-west-1", "kinesis shard", r -> AwsPriceQueries.kinesisShard(r), "0.017"),
                c("eu-west-1", "kinesis od stream", r -> AwsPriceQueries.kinesisOnDemandStream(r), "0.045"),
                c("eu-west-1", "cw logs", r -> AwsPriceQueries.cloudWatchLogsStorage(r), "0.03"),
                c("eu-west-1", "s3 std", r -> AwsPriceQueries.s3Storage(r, false), "0:0.023|51200:0.022|512000:0.021"),
                c("eu-west-1", "s3 ia", r -> AwsPriceQueries.s3Storage(r, true), "0.0125"),
                c("us-east-1", "redshift dc2.large", r -> AwsPriceQueries.redshiftNode(r, "dc2.large").orElseThrow(), "0.25"),
                c("us-east-1", "redshift ra3.xlplus", r -> AwsPriceQueries.redshiftNode(r, "ra3.xlplus").orElseThrow(), "1.086"),
                c("us-east-1", "opensearch r6g.large", r -> AwsPriceQueries.openSearchInstance(r, "r6g.large.search").orElseThrow(), "0.167"),
                c("us-east-1", "opensearch m6g.large", r -> AwsPriceQueries.openSearchInstance(r, "m6g.large.search").orElseThrow(), "0.128"),
                c("us-east-1", "os storage gp2", r -> AwsPriceQueries.openSearchStorage(r, "gp2").orElseThrow(), "0.135"),
                c("us-east-1", "os storage gp3", r -> AwsPriceQueries.openSearchStorage(r, "gp3").orElseThrow(), "0.122"),
                c("us-east-1", "os storage io1", r -> AwsPriceQueries.openSearchStorage(r, "io1").orElseThrow(), "0.169"),
                c("us-east-1", "os storage standard", r -> AwsPriceQueries.openSearchStorage(r, "standard").orElseThrow(), "0.067"),
                c("us-east-1", "os io1 iops", r -> AwsPriceQueries.openSearchIo1Iops(r), "0.088"),
                c("us-east-1", "sagemaker host", r -> AwsPriceQueries.sageMakerHosting(r, "ml.m5.large").orElseThrow(), "0.115"),
                c("us-east-1", "msk broker", r -> AwsPriceQueries.mskBroker(r, "kafka.m5.large").orElseThrow(), "0.21"),
                c("us-east-1", "msk express", r -> AwsPriceQueries.mskBroker(r, "express.m7g.large").orElseThrow(), "0.408"),
                c("us-east-1", "msk storage", r -> AwsPriceQueries.mskStorage(r), "0.1"),
                c("us-east-1", "msk tput", r -> AwsPriceQueries.mskProvisionedThroughput(r), "0.08"),
                c("us-east-1", "docdb r5.large", r -> AwsPriceQueries.docDbInstance(r, "db.r5.large", false).orElseThrow(), "0.277"),
                c("us-east-1", "docdb r5.large iopt", r -> AwsPriceQueries.docDbInstance(r, "db.r5.large", true).orElseThrow(), "0.3047"),
                c("us-east-1", "neptune r5.large", r -> AwsPriceQueries.neptuneInstance(r, "db.r5.large", false).orElseThrow(), "0.348"),
                c("us-east-1", "neptune r5.large iopt", r -> AwsPriceQueries.neptuneInstance(r, "db.r5.large", true).orElseThrow(), "0.469"),
                c("us-east-1", "memorydb redis", r -> AwsPriceQueries.memoryDbNode(r, "db.r6g.large", "redis").orElseThrow(), "0.309"),
                c("us-east-1", "memorydb valkey", r -> AwsPriceQueries.memoryDbNode(r, "db.r6g.large", "valkey").orElseThrow(), "0.2163"),
                c("us-east-1", "emr fee", r -> AwsPriceQueries.emrFee(r, "m5.xlarge").orElseThrow(), "0.048"),
                c("us-east-1", "ec2 m5.xlarge linux", r -> AwsPriceQueries.ec2Instance(r, "m5.xlarge", "Linux", "NA", null), "0.192"),
                c("us-east-1", "ec2 m5.large linux", r -> AwsPriceQueries.ec2Instance(r, "m5.large", "Linux", "NA", null), "0.096"),
                c("us-east-1", "odcr unused m5.large linux", r -> AwsPriceQueries.ec2UnusedReservation(r, "m5.large", "Linux", "NA", null), "0.096"),
                c("us-east-1", "resolver", r -> AwsPriceQueries.route53ResolverEni(r, false), "0.125"),
                c("us-east-1", "resolver doh", r -> AwsPriceQueries.route53ResolverEni(r, true), "0.125"),
                c("us-east-1", "nfw endpoint", r -> AwsPriceQueries.networkFirewallEndpoint(r), "0.395"),
                c("us-east-1", "nfw tls", r -> AwsPriceQueries.networkFirewallAdvancedInspection(r), "0.38"),
                c("us-east-1", "vpce", r -> AwsPriceQueries.vpcInterfaceEndpoint(r), "0.01"),
                c("us-east-1", "tgw vpc", r -> AwsPriceQueries.transitGatewayVpcAttachment(r), "0.05"),
                c("ap-south-1", "redshift dc2.large", r -> AwsPriceQueries.redshiftNode(r, "dc2.large").orElseThrow(), "0.315"),
                c("ap-south-1", "redshift ra3.xlplus", r -> AwsPriceQueries.redshiftNode(r, "ra3.xlplus").orElseThrow(), "1.235"),
                c("ap-south-1", "opensearch r6g.large", r -> AwsPriceQueries.openSearchInstance(r, "r6g.large.search").orElseThrow(), "0.108"),
                c("ap-south-1", "opensearch m6g.large", r -> AwsPriceQueries.openSearchInstance(r, "m6g.large.search").orElseThrow(), "0.084"),
                c("ap-south-1", "os storage gp2", r -> AwsPriceQueries.openSearchStorage(r, "gp2").orElseThrow(), "0.154"),
                c("ap-south-1", "os storage gp3", r -> AwsPriceQueries.openSearchStorage(r, "gp3").orElseThrow(), "0.1391"),
                c("ap-south-1", "os storage io1", r -> AwsPriceQueries.openSearchStorage(r, "io1").orElseThrow(), "0.177"),
                c("ap-south-1", "os storage standard", r -> AwsPriceQueries.openSearchStorage(r, "standard").orElseThrow(), "0.108"),
                c("ap-south-1", "os io1 iops", r -> AwsPriceQueries.openSearchIo1Iops(r), "0.092"),
                c("ap-south-1", "sagemaker host", r -> AwsPriceQueries.sageMakerHosting(r, "ml.m5.large").orElseThrow(), "0.121"),
                c("ap-south-1", "msk broker", r -> AwsPriceQueries.mskBroker(r, "kafka.m5.large").orElseThrow(), "0.221"),
                c("ap-south-1", "msk express", r -> AwsPriceQueries.mskBroker(r, "express.m7g.large").orElseThrow(), "0.2916"),
                c("ap-south-1", "msk storage", r -> AwsPriceQueries.mskStorage(r), "0.114"),
                c("ap-south-1", "msk tput", r -> AwsPriceQueries.mskProvisionedThroughput(r), "0.0912"),
                c("ap-south-1", "docdb r5.large", r -> AwsPriceQueries.docDbInstance(r, "db.r5.large", false).orElseThrow(), "0.315"),
                c("ap-south-1", "docdb r5.large iopt", r -> AwsPriceQueries.docDbInstance(r, "db.r5.large", true).orElseThrow(), "0.3465"),
                c("ap-south-1", "neptune r5.large", r -> AwsPriceQueries.neptuneInstance(r, "db.r5.large", false).orElseThrow(), "0.4"),
                c("ap-south-1", "neptune r5.large iopt", r -> AwsPriceQueries.neptuneInstance(r, "db.r5.large", true).orElseThrow(), "0.54"),
                c("ap-south-1", "memorydb redis", r -> AwsPriceQueries.memoryDbNode(r, "db.r6g.large", "redis").orElseThrow(), "0.317"),
                c("ap-south-1", "memorydb valkey", r -> AwsPriceQueries.memoryDbNode(r, "db.r6g.large", "valkey").orElseThrow(), "0.2219"),
                c("ap-south-1", "emr fee", r -> AwsPriceQueries.emrFee(r, "m5.xlarge").orElseThrow(), "0.048"),
                c("ap-south-1", "ec2 m5.xlarge linux", r -> AwsPriceQueries.ec2Instance(r, "m5.xlarge", "Linux", "NA", null), "0.202"),
                c("ap-south-1", "ec2 m5.large linux", r -> AwsPriceQueries.ec2Instance(r, "m5.large", "Linux", "NA", null), "0.101"),
                c("ap-south-1", "odcr unused m5.large linux", r -> AwsPriceQueries.ec2UnusedReservation(r, "m5.large", "Linux", "NA", null), "0.101"),
                c("ap-south-1", "resolver", r -> AwsPriceQueries.route53ResolverEni(r, false), "0.125"),
                c("ap-south-1", "resolver doh", r -> AwsPriceQueries.route53ResolverEni(r, true), "0.125"),
                c("ap-south-1", "nfw endpoint", r -> AwsPriceQueries.networkFirewallEndpoint(r), "0.395"),
                c("ap-south-1", "nfw tls", r -> AwsPriceQueries.networkFirewallAdvancedInspection(r), "0.38"),
                c("ap-south-1", "vpce", r -> AwsPriceQueries.vpcInterfaceEndpoint(r), "0.013"),
                c("ap-south-1", "tgw vpc", r -> AwsPriceQueries.transitGatewayVpcAttachment(r), "0.07"),
                c("ap-south-2", "redshift dc2.large", r -> AwsPriceQueries.redshiftNode(r, "dc2.large").orElseThrow(), "0.315"),
                c("ap-south-2", "redshift ra3.xlplus", r -> AwsPriceQueries.redshiftNode(r, "ra3.xlplus").orElseThrow(), "1.235"),
                c("ap-south-2", "opensearch r6g.large", r -> AwsPriceQueries.openSearchInstance(r, "r6g.large.search").orElseThrow(), "0.108"),
                c("ap-south-2", "opensearch m6g.large", r -> AwsPriceQueries.openSearchInstance(r, "m6g.large.search").orElseThrow(), "0.084"),
                c("ap-south-2", "os storage gp2", r -> AwsPriceQueries.openSearchStorage(r, "gp2").orElseThrow(), "0.154"),
                c("ap-south-2", "os storage gp3", r -> AwsPriceQueries.openSearchStorage(r, "gp3").orElseThrow(), "0.1391"),
                c("ap-south-2", "os storage io1", r -> AwsPriceQueries.openSearchStorage(r, "io1").orElseThrow(), "0.177"),
                c("ap-south-2", "os storage standard", r -> AwsPriceQueries.openSearchStorage(r, "standard").orElseThrow(), "0.108"),
                c("ap-south-2", "os io1 iops", r -> AwsPriceQueries.openSearchIo1Iops(r), "0.092"),
                c("ap-south-2", "sagemaker host", r -> AwsPriceQueries.sageMakerHosting(r, "ml.m5.large").orElseThrow(), "0.121"),
                c("ap-south-2", "msk broker", r -> AwsPriceQueries.mskBroker(r, "kafka.m5.large").orElseThrow(), "0.221"),
                c("ap-south-2", "msk express", r -> AwsPriceQueries.mskBroker(r, "express.m7g.large").orElseThrow(), "0.2916"),
                c("ap-south-2", "msk storage", r -> AwsPriceQueries.mskStorage(r), "0.114"),
                c("ap-south-2", "msk tput", r -> AwsPriceQueries.mskProvisionedThroughput(r), "0.0912"),
                c("ap-south-2", "docdb r5.large", r -> AwsPriceQueries.docDbInstance(r, "db.r5.large", false).orElseThrow(), "0.315"),
                c("ap-south-2", "docdb r5.large iopt", r -> AwsPriceQueries.docDbInstance(r, "db.r5.large", true).orElseThrow(), "0.3465"),
                c("ap-south-2", "neptune r5.large", r -> AwsPriceQueries.neptuneInstance(r, "db.r5.large", false).orElseThrow(), "0.3828"),
                c("ap-south-2", "neptune r5.large iopt", r -> AwsPriceQueries.neptuneInstance(r, "db.r5.large", true).orElseThrow(), "0.5159"),
                c("ap-south-2", "memorydb redis", r -> AwsPriceQueries.memoryDbNode(r, "db.r6g.large", "redis").orElseThrow(), "NOT_FOUND"),
                c("ap-south-2", "memorydb valkey", r -> AwsPriceQueries.memoryDbNode(r, "db.r6g.large", "valkey").orElseThrow(), "NOT_FOUND"),
                c("ap-south-2", "emr fee", r -> AwsPriceQueries.emrFee(r, "m5.xlarge").orElseThrow(), "0.048"),
                c("ap-south-2", "ec2 m5.xlarge linux", r -> AwsPriceQueries.ec2Instance(r, "m5.xlarge", "Linux", "NA", null), "0.202"),
                c("ap-south-2", "ec2 m5.large linux", r -> AwsPriceQueries.ec2Instance(r, "m5.large", "Linux", "NA", null), "0.101"),
                c("ap-south-2", "odcr unused m5.large linux", r -> AwsPriceQueries.ec2UnusedReservation(r, "m5.large", "Linux", "NA", null), "0.101"),
                c("ap-south-2", "resolver", r -> AwsPriceQueries.route53ResolverEni(r, false), "0.125"),
                c("ap-south-2", "resolver doh", r -> AwsPriceQueries.route53ResolverEni(r, true), "0.125"),
                c("ap-south-2", "nfw endpoint", r -> AwsPriceQueries.networkFirewallEndpoint(r), "0.535"),
                c("ap-south-2", "nfw tls", r -> AwsPriceQueries.networkFirewallAdvancedInspection(r), "0.38"),
                c("ap-south-2", "vpce", r -> AwsPriceQueries.vpcInterfaceEndpoint(r), "0.013"),
                c("ap-south-2", "tgw vpc", r -> AwsPriceQueries.transitGatewayVpcAttachment(r), "0.07"),
                c("eu-west-1", "redshift dc2.large", r -> AwsPriceQueries.redshiftNode(r, "dc2.large").orElseThrow(), "0.3"),
                c("eu-west-1", "redshift ra3.xlplus", r -> AwsPriceQueries.redshiftNode(r, "ra3.xlplus").orElseThrow(), "1.202"),
                c("eu-west-1", "opensearch r6g.large", r -> AwsPriceQueries.openSearchInstance(r, "r6g.large.search").orElseThrow(), "0.187"),
                c("eu-west-1", "opensearch m6g.large", r -> AwsPriceQueries.openSearchInstance(r, "m6g.large.search").orElseThrow(), "0.143"),
                c("eu-west-1", "os storage gp2", r -> AwsPriceQueries.openSearchStorage(r, "gp2").orElseThrow(), "0.149"),
                c("eu-west-1", "os storage gp3", r -> AwsPriceQueries.openSearchStorage(r, "gp3").orElseThrow(), "0.1342"),
                c("eu-west-1", "os storage io1", r -> AwsPriceQueries.openSearchStorage(r, "io1").orElseThrow(), "0.186"),
                c("eu-west-1", "os storage standard", r -> AwsPriceQueries.openSearchStorage(r, "standard").orElseThrow(), "0.074"),
                c("eu-west-1", "os io1 iops", r -> AwsPriceQueries.openSearchIo1Iops(r), "0.097"),
                c("eu-west-1", "sagemaker host", r -> AwsPriceQueries.sageMakerHosting(r, "ml.m5.large").orElseThrow(), "0.128"),
                c("eu-west-1", "msk broker", r -> AwsPriceQueries.mskBroker(r, "kafka.m5.large").orElseThrow(), "0.234"),
                c("eu-west-1", "msk express", r -> AwsPriceQueries.mskBroker(r, "express.m7g.large").orElseThrow(), "0.455"),
                c("eu-west-1", "msk storage", r -> AwsPriceQueries.mskStorage(r), "0.11"),
                c("eu-west-1", "msk tput", r -> AwsPriceQueries.mskProvisionedThroughput(r), "0.088"),
                c("eu-west-1", "docdb r5.large", r -> AwsPriceQueries.docDbInstance(r, "db.r5.large", false).orElseThrow(), "0.306"),
                c("eu-west-1", "docdb r5.large iopt", r -> AwsPriceQueries.docDbInstance(r, "db.r5.large", true).orElseThrow(), "0.3366"),
                c("eu-west-1", "neptune r5.large", r -> AwsPriceQueries.neptuneInstance(r, "db.r5.large", false).orElseThrow(), "0.384"),
                c("eu-west-1", "neptune r5.large iopt", r -> AwsPriceQueries.neptuneInstance(r, "db.r5.large", true).orElseThrow(), "0.518"),
                c("eu-west-1", "memorydb redis", r -> AwsPriceQueries.memoryDbNode(r, "db.r6g.large", "redis").orElseThrow(), "0.344"),
                c("eu-west-1", "memorydb valkey", r -> AwsPriceQueries.memoryDbNode(r, "db.r6g.large", "valkey").orElseThrow(), "0.2408"),
                c("eu-west-1", "emr fee", r -> AwsPriceQueries.emrFee(r, "m5.xlarge").orElseThrow(), "0.048"),
                c("eu-west-1", "ec2 m5.xlarge linux", r -> AwsPriceQueries.ec2Instance(r, "m5.xlarge", "Linux", "NA", null), "0.214"),
                c("eu-west-1", "ec2 m5.large linux", r -> AwsPriceQueries.ec2Instance(r, "m5.large", "Linux", "NA", null), "0.107"),
                c("eu-west-1", "odcr unused m5.large linux", r -> AwsPriceQueries.ec2UnusedReservation(r, "m5.large", "Linux", "NA", null), "0.107"),
                c("eu-west-1", "resolver", r -> AwsPriceQueries.route53ResolverEni(r, false), "0.125"),
                c("eu-west-1", "resolver doh", r -> AwsPriceQueries.route53ResolverEni(r, true), "0.125"),
                c("eu-west-1", "nfw endpoint", r -> AwsPriceQueries.networkFirewallEndpoint(r), "0.395"),
                c("eu-west-1", "nfw tls", r -> AwsPriceQueries.networkFirewallAdvancedInspection(r), "0.489"),
                c("eu-west-1", "vpce", r -> AwsPriceQueries.vpcInterfaceEndpoint(r), "0.011"),
                c("eu-west-1", "tgw vpc", r -> AwsPriceQueries.transitGatewayVpcAttachment(r), "0.05")
        );
    }

    @ParameterizedTest(name = "{0} {1} = {3}")
    @MethodSource("cases")
    @DisplayName("each query selects the one price AWS lists for that resource in that region")
    void selectsTheListedPrice(String region, String name, Function<String, PriceQuery> query, String expected) {
        PriceQuery q = query.apply(region);
        PriceSelector.Selection selection = PriceSelector.select(q, source.getProducts(q));
        assertThat(render(selection)).as(q.key() + ": " + selection.detail()).isEqualTo(expected);
    }

    @Test
    @DisplayName("every region recorded is covered by the cases, and every fixed price of a region is a case")
    void casesCoverEveryRegionAndFixedPrice() {
        Set<String> regions = new TreeSet<>();
        Set<String> keys = new TreeSet<>();
        cases().forEach(a -> {
            String region = (String) a.get()[0];
            @SuppressWarnings("unchecked")
            Function<String, PriceQuery> q = (Function<String, PriceQuery>) a.get()[2];
            regions.add(region);
            keys.add(q.apply(region).key());
        });
        assertThat(regions).isEqualTo(new TreeSet<>(source.regions()));
        for (String region : regions) {
            for (PriceQuery fixed : AwsPriceQueries.fixedPrices(region)) {
                assertThat(keys).as("fixed price without a live-data case").contains(fixed.key());
            }
        }
    }

    @Test
    @DisplayName("Hyderabad gp3 is the single-AZ $0.0912, not the Multi-AZ $0.1824 the old lookup took")
    void hyderabadGp3IsNotTheMultiAzProduct() {
        PriceQuery q = AwsPriceQueries.ebsStorage("ap-south-2", "gp3").orElseThrow();
        List<String> products = source.getProducts(q);
        assertThat(products).hasSizeGreaterThan(1); // both products come back from the server-side filters
        PriceSelector.Selection s = PriceSelector.select(q, products);
        assertThat(render(s)).isEqualTo("0.0912");
        assertThat(s.description()).doesNotContainIgnoringCase("multi-az");
    }

    @Test
    @DisplayName("without the licence filter a Windows rate is refused as ambiguous, not guessed")
    void windowsWithoutLicenceIsAmbiguous() {
        List<String> details = new ArrayList<>();
        for (String region : source.regions()) {
            PriceQuery q = AwsPriceQueries.ec2Instance(region, "t3.medium", "Windows", "NA", null);
            PriceSelector.Selection s = PriceSelector.select(q, source.getProducts(q));
            details.add(region + " " + s.status());
        }
        assertThat(details).allMatch(d -> d.endsWith("AMBIGUOUS"));
    }

    static String render(PriceSelector.Selection s) {
        if (s.status() != CatalogPrice.Status.FOUND) {
            return s.status().name();
        }
        List<PriceTier> tiers = s.tiers();
        if (tiers.size() == 1 && tiers.get(0).beginRange().signum() == 0 && tiers.get(0).endRange() == null) {
            return tiers.get(0).usd().toPlainString();
        }
        List<String> parts = new ArrayList<>();
        for (PriceTier t : tiers) {
            parts.add(t.beginRange().toPlainString() + ":" + t.usd().toPlainString());
        }
        return String.join("|", parts);
    }
}
