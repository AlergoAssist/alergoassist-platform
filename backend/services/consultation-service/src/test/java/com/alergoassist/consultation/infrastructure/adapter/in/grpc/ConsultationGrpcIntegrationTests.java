package com.alergoassist.consultation.infrastructure.adapter.in.grpc;

import com.alergoassist.consultation.application.ConsultationService;
import com.alergoassist.consultation.domain.Consultation;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.grpc.*;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.StreamObserver;
import io.grpc.netty.shaded.io.netty.handler.ssl.util.SelfSignedCertificate;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class ConsultationGrpcIntegrationTests {
    @Test
    void servesAuthenticatedJwtOverTls() throws Exception {
        KeyPair keys = keys();
        JwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) keys.getPublic()).build();
        ConsultationService application = Mockito.mock(ConsultationService.class);
        Consultation value = consultation();
        when(application.get(any(), any())).thenReturn(value);
        SelfSignedCertificate certificate = new SelfSignedCertificate("localhost");
        Server server = NettyServerBuilder.forPort(0).useTransportSecurity(certificate.certificate(), certificate.privateKey())
                .addService(new GrpcConsultationService(application)).intercept(GrpcSecurity.interceptor(decoder, true)).build().start();
        ManagedChannel channel = NettyChannelBuilder.forAddress("localhost", server.getPort())
                .sslContext(GrpcSslContexts.forClient().trustManager(certificate.certificate()).build()).build();
        try {
            ConsultationApiGrpc.ConsultationApiBlockingStub stub = authorized(channel, token(keys)).withDeadlineAfter(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(stub.get(GetRequest.newBuilder().setConsultationId(value.id().toString()).build()).getStatus()).isEqualTo("DRAFT");
        } finally {
            channel.shutdownNow(); server.shutdownNow(); certificate.delete();
        }
    }

    @Test
    void rejectsMissingJwtOnTlsServer() throws Exception {
        KeyPair keys = keys();
        JwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) keys.getPublic()).build();
        SelfSignedCertificate certificate = new SelfSignedCertificate("localhost");
        Server server = NettyServerBuilder.forPort(0).useTransportSecurity(certificate.certificate(), certificate.privateKey())
                .addService(new GrpcConsultationService(Mockito.mock(ConsultationService.class))).intercept(GrpcSecurity.interceptor(decoder, true)).build().start();
        ManagedChannel channel = NettyChannelBuilder.forAddress("localhost", server.getPort())
                .sslContext(GrpcSslContexts.forClient().trustManager(certificate.certificate()).build()).build();
        try {
            var stub = ConsultationApiGrpc.newBlockingStub(channel).withDeadlineAfter(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThatThrownBy(() -> stub.get(GetRequest.newBuilder().setConsultationId(UUID.randomUUID().toString()).build()))
                    .isInstanceOf(StatusRuntimeException.class)
                    .extracting("status").extracting("code").isEqualTo(Status.Code.UNAUTHENTICATED);
        } finally {
            channel.shutdownNow(); server.shutdownNow(); certificate.delete();
        }
    }

    @Test
    void rejectsMalformedJwtOnTlsServer() throws Exception {
        KeyPair keys = keys();
        JwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) keys.getPublic()).build();
        SelfSignedCertificate certificate = new SelfSignedCertificate("localhost");
        Server server = NettyServerBuilder.forPort(0).useTransportSecurity(certificate.certificate(), certificate.privateKey())
                .addService(new GrpcConsultationService(Mockito.mock(ConsultationService.class))).intercept(GrpcSecurity.interceptor(decoder, true)).build().start();
        ManagedChannel channel = NettyChannelBuilder.forAddress("localhost", server.getPort())
                .sslContext(GrpcSslContexts.forClient().trustManager(certificate.certificate()).build()).build();
        try {
            var stub = authorized(channel, "not-a-jwt").withDeadlineAfter(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThatThrownBy(() -> stub.get(GetRequest.newBuilder().setConsultationId(UUID.randomUUID().toString()).build()))
                    .isInstanceOf(StatusRuntimeException.class)
                    .extracting("status").extracting("code").isEqualTo(Status.Code.UNAUTHENTICATED);
        } finally {
            channel.shutdownNow(); server.shutdownNow(); certificate.delete();
        }
    }

    private static ConsultationApiGrpc.ConsultationApiBlockingStub authorized(ManagedChannel channel, String token) {
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
        headers.put(Metadata.Key.of("x-correlation-id", Metadata.ASCII_STRING_MARSHALLER), UUID.randomUUID().toString());
        return ConsultationApiGrpc.newBlockingStub(ClientInterceptors.intercept(channel, MetadataUtils.newAttachHeadersInterceptor(headers)));
    }

    private static String token(KeyPair keys) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder().subject(UUID.randomUUID().toString()).issuer("urn:alergoassist:identity").audience("alergoassist-api").issueTime(Date.from(now.minusSeconds(1))).expirationTime(Date.from(now.plusSeconds(300))).jwtID(UUID.randomUUID().toString()).claim("sid",UUID.randomUUID().toString()).claim("token_use","access").claim("roles",List.of("DOCTOR")).claim("permissions",List.of()).build();
        SignedJWT signed = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims); signed.sign(new RSASSASigner(keys.getPrivate())); return signed.serialize();
    }
    private static KeyPair keys() throws Exception { var generator=KeyPairGenerator.getInstance("RSA"); generator.initialize(2048); return generator.generateKeyPair(); }
    private static Consultation consultation() { Instant now=Instant.now(); return new Consultation(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),Consultation.Status.DRAFT,null,null,null,null,null,null,now,null,now,now,0); }
}
