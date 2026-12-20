/** 模型工具动作。 */
package io.devflow.domain;
import tools.jackson.databind.JsonNode;

public record Action(String name,JsonNode args,String model,Integer tokens) {}
