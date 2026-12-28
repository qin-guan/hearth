# The add-on folder is the whole build context, so build the jar first and copy it here:
#   ./kotlin package -m example --format=executable-jar
#   cp build/tasks/_example_executableJarJvm/example-jvm-executable.jar docker/addon/app.jar
FROM eclipse-temurin:21-jre
COPY app.jar run.sh /app/
RUN chmod +x /app/run.sh
CMD ["/app/run.sh"]
