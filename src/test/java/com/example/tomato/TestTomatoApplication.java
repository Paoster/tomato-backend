package com.example.tomato;

import org.springframework.boot.SpringApplication;

public class TestTomatoApplication {

	public static void main(String[] args) {
		SpringApplication.from(TomatoApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
