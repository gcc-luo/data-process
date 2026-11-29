package com.example.governance.workflow.config;

import org.apache.camel.CamelContext;
import org.apache.camel.spring.boot.CamelContextConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Apache Camel 配置
 * 
 * <p>配置 Camel 上下文的全局设置：
 * <ul>
 *   <li>启用流缓存（StreamCaching）支持大数据流式处理</li>
 *   <li>禁用 JMX 减少开销（生产环境可选）</li>
 * </ul>
 */
@Configuration
public class CamelConfiguration {
    
    @Bean
    public CamelContextConfiguration camelContextConfiguration() {
        return new CamelContextConfiguration() {
            @Override
            public void beforeApplicationStart(CamelContext context) {
                // 启用流缓存，支持大数据流式处理
                context.setStreamCaching(true);
                
                // 配置流缓存阈值（超过此大小会写入临时文件）
                contextStreamCaching(context).setSpoolThreshold(64 * 1024); // 64KB
                
                // 禁用 JMX 减少开销
                context.disableJMX();
            }
            
            @Override
            public void afterApplicationStart(CamelContext context) {
                // 启动后回调（可用于注册自定义组件等）
            }
        };
    }
    
    private org.apache.camel.spi.StreamCachingStrategy contextStreamCaching(CamelContext context) {
        return context.getStreamCachingStrategy();
    }
}
