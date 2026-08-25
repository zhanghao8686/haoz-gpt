package com.haozgpt.module.agent.tool;

import com.haozgpt.security.core.PublicHttpTargetPolicy;
import com.haozgpt.security.core.PublicHttpTargetPolicy.TargetRejectedException;
import com.haozgpt.web.error.HaozGptProblemException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class HttpToolTargetPolicy {

    private final PublicHttpTargetPolicy delegate;

    /**
     * 使用共享公网目标策略创建 HTTP 工具兼容包装。
     *
     * @param delegate 共享公网目标策略
     */
    @Autowired
    public HttpToolTargetPolicy(
            PublicHttpTargetPolicy delegate) {
        this.delegate = delegate;
    }

    /**
     * 使用明确主机和解析器创建可测试的目标策略。
     *
     * @param deploymentAllowedHosts 部署允许主机
     * @param hostResolver 域名解析器
     */
    public HttpToolTargetPolicy(
            Set<String> deploymentAllowedHosts,
            HostResolver hostResolver) {
        this.delegate = new PublicHttpTargetPolicy(
                deploymentAllowedHosts,
                hostResolver::resolve);
    }

    /**
     * 校验目标协议、主机白名单和 DNS 解析结果。
     *
     * @param targetUri 目标地址
     * @param toolAllowedHosts 工具自身允许主机
     */
    public void validate(URI targetUri, Set<String> toolAllowedHosts) {
        try {
            delegate.validate(targetUri, toolAllowedHosts);
        } catch (TargetRejectedException exception) {
            throw targetRejected(exception.getMessage());
        }
    }

    /**
     * 创建稳定且不泄露目标细节的拒绝错误。
     *
     * @param detail 错误说明
     * @return 目标拒绝错误
     */
    private HaozGptProblemException targetRejected(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "http-tool-target-rejected",
                "HTTP 工具目标被拒绝",
                detail);
    }

    @FunctionalInterface
    public interface HostResolver {

        /**
         * 解析主机的全部地址。
         *
         * @param host 主机名
         * @return 解析地址
         * @throws UnknownHostException 主机无法解析
         */
        InetAddress[] resolve(String host) throws UnknownHostException;
    }
}
