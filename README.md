TaxiGPT

A taxi booking and dispatch system built with Java and Spring Boot.

Overview

TaxiGPT is a web-based taxi management system that connects passengers and drivers through an automated order dispatch process.

The project includes a real-time map interface, driver management, order processing, and an administration panel.

Tech Stack

- Java 21
- Spring Boot 3
- PostgreSQL
- JDBC Template
- HTML, CSS, JavaScript
- Leaflet Maps
- Maven

Features

- User authentication and role-based access (Client, Driver, Admin)
- Taxi order creation and management
- Automated driver dispatch
- Driver online/offline status
- Real-time vehicle locations on the map
- Admin dashboard and management tools
- DEMO mode with virtual drivers
- Automatic demo order handling

Project Structure

TaxiGPT/
├── .mvn/
├── src/
│   ├── main/
│   │   ├── java/
│   │   └── resources/
│   └── test/
├── pom.xml
├── mvnw
└── mvnw.cmd

Requirements

- Java 21
- PostgreSQL
- Maven (or Maven Wrapper)

Running the Project

1. Clone the repository.
2. Configure your PostgreSQL database.
3. Set the required application environment variables.
4. Run the application using Maven:

./mvnw spring-boot:run

On Windows:

mvnw.cmd spring-boot:run

Project Status

Developed as a software engineering project.
