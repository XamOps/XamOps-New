package com.xammer.cloud.service.autospotting.aws;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import static org.assertj.core.api.Assertions.assertThat;
class AwsErrorsOwnCredentialsTest {
    private static AwsServiceException denied(String code) {
        return AwsServiceException.builder().statusCode(403)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).message("m").build();
    }
    @Test
    void expiredCredentialsAreOurOutageNotAPermissionProblem() {
        assertThat(AwsErrors.classify(denied("ExpiredToken"))).isEqualTo(ErrorKind.TRANSIENT);
        assertThat(AwsErrors.classify(denied("InvalidClientTokenId"))).isEqualTo(ErrorKind.TRANSIENT);
    }
    @Test
    void aRealAccessDeniedStaysAPermissionProblem() {
        assertThat(AwsErrors.classify(denied("AccessDenied"))).isEqualTo(ErrorKind.PERMISSION);
    }
}
