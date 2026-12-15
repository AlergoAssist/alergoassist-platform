package com.alergoassist.consultation.infrastructure.config;

import com.alergoassist.consultation.infrastructure.adapter.in.grpc.*; import io.grpc.Server; import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder; import jakarta.annotation.PreDestroy; import java.nio.file.Path; import org.springframework.beans.factory.annotation.Value; import org.springframework.context.annotation.*; import org.springframework.security.oauth2.jwt.JwtDecoder;

@Configuration
class GrpcConfiguration {
    private Server server;
    @Bean(initMethod="start") Server consultationGrpcServer(@Value("${consultation.grpc.port}") int port, @Value("${consultation.grpc.tls-enabled}") boolean tls, @Value("${consultation.grpc.certificate}") String certificate, @Value("${consultation.grpc.private-key}") String privateKey, @Value("${consultation.grpc.max-message-bytes}") int maxMessageBytes, @Value("${consultation.grpc.require-deadline}") boolean requireDeadline, GrpcConsultationService service, JwtDecoder decoder){
        if (maxMessageBytes <= 0) throw new IllegalArgumentException("gRPC message size must be positive.");
        var builder=NettyServerBuilder.forPort(port).maxInboundMessageSize(maxMessageBytes).addService(service).intercept(GrpcSecurity.interceptor(decoder, requireDeadline));
        if(tls){ if(certificate.isBlank()||privateKey.isBlank()) throw new IllegalStateException("gRPC TLS certificate and private key are required."); builder.useTransportSecurity(Path.of(certificate).toFile(),Path.of(privateKey).toFile()); }
        server=builder.build(); return server;
    }
    @PreDestroy void stop(){if(server!=null)server.shutdown();}
}
