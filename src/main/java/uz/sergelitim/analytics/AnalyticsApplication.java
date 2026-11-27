package uz.sergelitim.analytics;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class AnalyticsApplication {

    public static void main(String[] args) {
        SpringApplication.run(AnalyticsApplication.class, args);
        System.out.println("==================================================");
        System.out.println("🚀 Sergeli TIM Tahliliy Tizimi muvaffaqiyatli ishga tushdi!");
        System.out.println("🌐 Veb-portal manzili: http://localhost:8090");
        System.out.println("🤖 Telegram Bot: @Sergeli_TIM_Analitika_bot");
        System.out.println("==================================================");
    }
}
