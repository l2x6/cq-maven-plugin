/*
 * Copyright (c) 2020 CQ Maven Plugin
 * project contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.l2x6.cq.maven.prod;

import eu.maveniverse.domtrip.Comment;
import eu.maveniverse.domtrip.Document;
import eu.maveniverse.domtrip.Editor;
import eu.maveniverse.domtrip.Element;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.DepthWalk.RevWalk;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.PathFilter;
import org.l2x6.pom.tuner.Comparators;
import org.l2x6.pom.tuner.MavenSourceTree;
import org.l2x6.pom.tuner.MavenSourceTree.ActiveProfiles;
import org.l2x6.pom.tuner.PomTransformer;
import org.l2x6.pom.tuner.PomTransformer.ContainerElement;
import org.l2x6.pom.tuner.PomTransformer.NodeGavtcs;
import org.l2x6.pom.tuner.PomTransformer.ProjectElement;
import org.l2x6.pom.tuner.PomTransformer.TextElement;
import org.l2x6.pom.tuner.PomTransformer.TransformationContext;
import org.l2x6.pom.tuner.model.Dependency;
import org.l2x6.pom.tuner.model.Ga;
import org.l2x6.pom.tuner.model.Gavtc.Type;
import org.l2x6.pom.tuner.model.Gavtcs;
import org.l2x6.pom.tuner.model.GavtcsPattern;
import org.l2x6.pom.tuner.transform.Modules;
import org.l2x6.pom.tuner.transform.Parent;
import org.l2x6.pom.tuner.transform.Siblings;

/**
 * Initialize a CEQ product branch.
 *
 * @since 3.0.0
 */
@Mojo(name = "prod-init", threadSafe = true, requiresProject = false, inheritByDefault = false)
public class ProdInitMojo extends AbstractMojo {

    private static final String RHBAC_SNAPSHOT_SUFFIX = ".rhbac-SNAPSHOT";

    /** The groupId of the Develocity Maven extensions */
    private static final String DEVELOCITY_GROUP_ID = "com.gradle";

    /**
     * The basedir
     *
     * @since 3.0.0
     */
    @Parameter(property = "cq.basedir", defaultValue = "${project.basedir}")
    File basedir;

    /**
     * Encoding to read and write files in the current source tree
     *
     * @since 0.40.0
     */
    @Parameter(defaultValue = "utf-8", required = true, property = "cq.encoding")
    String encoding;
    Charset charset;

    @Parameter(defaultValue = ProdExcludesMojo.CAMEL_QUARKUS_PRODUCT_SOURCE_JSON_PATH, required = true, property = "cq.productJson")
    File productJson;

    /**
     * Skip the execution of this mojo.
     *
     * @since 3.0.0
     */
    @Parameter(property = "cq.prod-init.skip", defaultValue = "false")
    boolean skip;

    /**
     * The current project's version
     *
     * @since 3.0.0
     */
    @Parameter(defaultValue = "${project.version}", readonly = true)
    String version;

    /**
     * A name of a product branch from which the current branch should be initilized.
     *
     * @since 3.0.0
     */
    @Parameter(property = "cq.fromBranch", required = true)
    String fromBranch;

    /**
     * The root directory of the Camel Quarkus source tree.
     *
     * @since 3.0.0
     */
    @Parameter(property = "maven.multiModuleProjectDirectory", readonly = true)
    File multiModuleProjectDirectory;

    @Parameter(defaultValue = "${plugin}", readonly = true)
    private PluginDescriptor pluginDescriptor;

    /**
     * The Camel version
     *
     * @since 3.0.0
     */
    @Parameter(property = "camel.version")
    String camelVersion;

    /**
     * Quarkus version
     *
     * @since 3.0.0
     */
    @Parameter(property = "quarkus.version", required = true)
    String quarkusVersion;

    /**
     * Quarkiverse CXF version
     *
     * @since 3.3.0
     */
    @Parameter(property = "quarkiverse-cxf.version", required = true)
    String quarkiverseCxfVersion;

    /**
     * Camel fusesource (sap &cics) version
     *
     * @since 4.4.6
     */
    @Parameter(property = "camel-fusesource.version")
    String camelFusesourceVersion;

    /**
     * Camel Kamelets version
     *
     * @since 4.17.2
     */
    @Parameter(property = "camel-kamelets.version")
    String camelKameletsVersion;

    /**
     * Version of {@code tools.profiler:async-profiler} used by Flink
     *
     * @since 4.21.0
     */
    @Parameter(defaultValue = "${asprof.version}", required = true)
    String asyncProfilerVersion;

    /** {@inheritDoc} */
    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping as requested by the user");
            return;
        }
        charset = Charset.forName(encoding);

        final String majorVersion = version.split("\\.")[0];

        if (version.endsWith(RHBAC_SNAPSHOT_SUFFIX)) {
            throw new IllegalStateException(
                    "This branch seems to have been initialized already, because it already has a version ending with '"
                            + RHBAC_SNAPSHOT_SUFFIX + "'");
        }
        if (version.endsWith("-SNAPSHOT")) {
            throw new IllegalStateException(
                    "Cannot initialize a -SNAPSHOT version; expecting a release version, such as 2.7.1");
        }

        /* Add .rhbac-SNAPSHOT suffix to the version */
        final ActiveProfiles profiles = ActiveProfiles.of();
        final Path pomXmlPath = basedir.toPath().resolve("pom.xml");
        final MavenSourceTree t = MavenSourceTree.of(pomXmlPath, charset, Dependency::isVirtual);
        t.setVersions(version + RHBAC_SNAPSHOT_SUFFIX, profiles);

        /* Edit root pom.xml */
        PomTransformer.builder().charset(charset).transformers(
                (TransformationContext context) -> {

                    /* Add some community props */
                    final ContainerElement props = context.getOrAddContainerElement("properties");

                    getLog().info("Adding to pom.xml: camel-community-version property");
                    props.addChildTextElementIfNeeded("camel-community-version",
                            "${camel.major.minor}." + camelVersion.split("\\.")[2],
                            Comparator.comparing(Map.Entry::getKey, Comparators.before("camel.version")));

                    getLog().info("Adding to pom.xml: camel-quarkus-community.version property");
                    props.addChildTextElementIfNeeded("camel-quarkus-community.version", version,
                            Comparator.comparing(Map.Entry::getKey, Comparators.before("cassandra-quarkus.version")));

                    if (camelKameletsVersion == null) {
                        camelKameletsVersion = "${camel.version}";
                    }
                    getLog().info("Adding to pom.xml: camel-kamelets.version property");
                    props.addChildTextElementIfNeeded("camel-kamelets.version", camelKameletsVersion,
                            Comparator.comparing(Map.Entry::getKey, Comparators.before("cassandra-quarkus.version")));

                    if (camelFusesourceVersion == null) {
                        camelFusesourceVersion = "${camel.version}";
                    }
                    getLog().info("Adding to pom.xml: camel-fusesource.version property " + camelFusesourceVersion);
                    props.addChildTextElementIfNeeded("camel-fusesource.version", camelFusesourceVersion,
                            Comparator.comparing(Map.Entry::getKey, Comparators.before("camel-kamelets.version")));

                    getLog().info("Adding to pom.xml: async-profiler.version property " + asyncProfilerVersion);
                    props.addChildTextElementIfNeeded("async-profiler.version", asyncProfilerVersion,
                            Comparator.comparing(Map.Entry::getKey, Comparators.after("camel-kamelets.version")));

                    addProperty(
                            props,
                            "sapidoc",
                            "3.1.4",
                            " @sync org.fusesource:camel-sap-parent:${camel-fusesource.version} dep:com.sap.conn.idoc:sapidoc3 ",
                            Comparators.after("camel-fusesource.version"),
                            getLog()::info);
                    addProperty(
                            props,
                            "sapjco3",
                            "3.1.12",
                            " @sync org.fusesource:camel-sap-parent:${camel-fusesource.version} dep:com.sap.conn.jco:sapjco3 ",
                            Comparators.after("camel-fusesource.version"),
                            getLog()::info);

                    //ctgClient.version is hardcoded as 9.2, we do nor expect this value to be changed in the future
                    getLog().info("Adding to pom.xml: ctgClient.version property 9.2 ");
                    props.addChildTextElementIfNeeded("ctgClient.version", "9.2",
                            Comparator.comparing(Map.Entry::getKey, Comparators.before("commons-validator.version")));

                    //value for cics.container.image is hardcoded, if change is required - manual fix has to be done in the prod branch
                    getLog().info(
                            "Adding to pom.xml: cics.container.image property images.paas.redhat.com/fuseqe/ibm-cicstg-container-linux-x86-trial:10.1");
                    props.addChildTextElementIfNeeded("cics.container.image",
                            "images.paas.redhat.com/fuseqe/ibm-cicstg-container-linux-x86-trial:10.1",
                            Comparator.comparing(Map.Entry::getKey, Comparators.before("cassandra.container.image")));

                    getLog().info("Adding to pom.xml: quarkus-community.version property");
                    props.addChildTextElementIfNeeded("quarkus-community.version", quarkusVersion,
                            Comparator.comparing(Map.Entry::getKey, Comparators.after("quarkus.version")));

                    getLog().info("Adding to pom.xml: quarkiverse-cxf-community.version property");
                    props.addChildTextElementIfNeeded("quarkiverse-cxf-community.version", quarkiverseCxfVersion,
                            Comparator.comparing(Map.Entry::getKey, Comparators.after("quarkiverse-cxf.version")));

                    getLog().info("Adding to pom.xml: graalvm-community.version property");
                    props.addChildTextElementIfNeeded("graalvm-community.version", "${graalvm.version}",
                            Comparator.comparing(Map.Entry::getKey, Comparators.after("graalvm.version")));

                    // Explicitly use the following version for xalan as it has a CVE fix and a class loading fix currently unreleased in community.
                    props.getChildContainerElement("xalan.version").ifPresent(xalanVersion -> {
                        xalanVersion.getNode().textContent("2.7.3.redhat-00001");
                    });

                    getLog().info("Setting camel-quarkus.extension.finder.strict = false in pom.xml");
                    props.addOrSetChildTextElement("camel-quarkus.extension.finder.strict", "false");

                    /* Fix known problematic version properties in @sync comments */
                    Consumer<ContainerElement> syncCommentVersionTransformer = element -> {
                        Comment comment = element.nextSiblingCommentNode();
                        if (comment != null) {
                            String commentData = comment.content();
                            String updatedCommentData = commentData.replace("camel.version", "camel-community-version");
                            updatedCommentData = updatedCommentData.replace("quarkus.version", "quarkus-community.version");
                            comment.content(updatedCommentData);
                        }
                    };

                    Stream.of(
                            "assertj.version",
                            "caffeine.version",
                            "graalvm.version",
                            "graalvm-docs.version",
                            "jxmpp.version",
                            "sshd.version")
                            .map(props::getChildContainerElement)
                            .forEach(property -> property.ifPresent(syncCommentVersionTransformer));

                    /*
                     * Set cq-plugin.version to the version of the currently executing mojo if it is newer than the
                     * one on pom.xml
                     */
                    final String currentCqVersion = pluginDescriptor.getVersion();
                    final String availableCqPluginVersion = props.getChildContainerElement("cq-plugin.version")
                            .orElseThrow(() -> new IllegalStateException(
                                    "Could not find cq-plugin.version property in the root pom.xml file"))
                            .getNode().textContent();
                    if (new ComparableVersion(availableCqPluginVersion)
                            .compareTo(new ComparableVersion(currentCqVersion)) < 0) {
                        getLog().info("Upgrading in pom.xml: cq-plugin.version " + availableCqPluginVersion + " -> "
                                + currentCqVersion);
                        props.addOrSetChildTextElement("cq-plugin.version", currentCqVersion);
                    }

                    /* Remove docs module */
                    ProjectElement profileParent = context.getProject();
                    final ContainerElement modules = profileParent.getOrAddChildContainerElement("modules");
                    getLog().info("Removing from pom.xml: docs module");
                    modules.childTextElementsStream()
                            .filter(module -> "docs".equals(module.getTextContent()))
                            .findFirst()
                            .ifPresent(module -> module.remove(Siblings.previous(Siblings.commentsOrWhitespace())));

                    /* Add product module */
                    getLog().info("Adding to pom.xml: product module");
                    modules.addChildTextElement("module", "product");

                    /* Change the version of camel-build-tools under license-maven-plugin to camel-community-version */
                    final ContainerElement managedPlugins = context.getOrAddContainerElements("build", "pluginManagement",
                            "plugins");
                    final ContainerElement licensePlugin = managedPlugins.childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(GavtcsPattern.of("com.mycila:license-maven-plugin"))
                            .findFirst()
                            .orElseThrow()
                            .getNode();
                    final ContainerElement buildToolsDep = licensePlugin
                            .getOrAddChildContainerElement("dependencies")
                            .getOrAddChildContainerElement("dependency");
                    final String camelCommunityVersion = "${camel-community-version}";
                    getLog().info("Setting version in pom.xml: camel-buildtools "
                            + buildToolsDep.getChildContainerElement("version").get().getNode().textContent() + " -> "
                            + camelCommunityVersion);
                    buildToolsDep.asGavtcsElement().setVersion(camelCommunityVersion);

                    ContainerElement mappingsElement = licensePlugin
                            .getChildContainerElement("configuration", "mapping")
                            .orElseThrow(() -> new IllegalStateException(
                                    "Could not find <mappings> in the cofiguration of com.mycila:license-maven-plugin"));
                    mappingsElement.addChildTextElementIfNeeded("Jenkinsfile.redhat", "SLASHSTAR_STYLE",
                            Comparator.comparing(Map.Entry::getKey, Comparators.after("Jenkinsfile")));

                    /* Add cq-prod-maven-plugin twice */
                    final Gavtcs cqProdMavenPluginGav = new Gavtcs("org.l2x6.cq", "cq-prod-maven-plugin",
                            "${cq-plugin.version}");
                    getLog().info("Adding to pom.xml: " + cqProdMavenPluginGav);
                    managedPlugins.addGavtcsIfNeeded(cqProdMavenPluginGav,
                            Gavtcs.groupFirstComparator());

                    final ContainerElement plugins = context.getOrAddContainerElements("build", "plugins");
                    final ContainerElement cqPluginElement = plugins
                            .addGavtcs(new Gavtcs("org.l2x6.cq", "cq-prod-maven-plugin", null));
                    final ContainerElement execution = cqPluginElement.getOrAddChildContainerElement("executions")
                            .getOrAddChildContainerElement("execution");
                    execution.addChildTextElement("id", "check-excludes");
                    execution.addChildTextElement("phase", "validate");
                    execution.addChildTextElement("inherited", "false");
                    final ContainerElement goals = execution.getOrAddChildContainerElement("goals");
                    goals.addChildTextElement("goal", "prod-excludes-check");

                    /* Change quarkus-enforcer-rules to use the community version in full profile*/
                    final ContainerElement profileFull = context.getOrAddProfileParent("full");
                    final ContainerElement fullPlugins = profileFull.getOrAddChildContainerElement("build")
                            .getOrAddChildContainerElement("plugins");
                    final ContainerElement enforcerPlugin = fullPlugins.childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(gavtcs -> "org.apache.maven.plugins".equals(gavtcs.getGroupId())
                                    && "maven-enforcer-plugin".equals(gavtcs.getArtifactId()))
                            .findFirst()
                            .orElseThrow()
                            .getNode();
                    final ContainerElement quarkusEnforcerRulesDep = enforcerPlugin
                            .getOrAddChildContainerElement("dependencies")
                            .childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(gavtcs -> "io.quarkus".equals(gavtcs.getGroupId())
                                    && "quarkus-enforcer-rules".equals(gavtcs.getArtifactId()))
                            .findFirst()
                            .orElseThrow()
                            .getNode();
                    final String quarkusCommunityVersion = "${quarkus-community.version}";
                    getLog().info("Setting version in pom.xml: quarkus-enforcer-rules "
                            + quarkusEnforcerRulesDep.getChildContainerElement("version").get().getNode().textContent()
                            + " -> "
                            + quarkusCommunityVersion);
                    quarkusEnforcerRulesDep.asGavtcsElement().setVersion(quarkusCommunityVersion);
                }).transform(pomXmlPath);

        /* Edit catalog/pom.xml */
        PomTransformer.builder().charset(charset).transformers(
                (TransformationContext context) -> {

                    final ContainerElement plugins = context.getOrAddContainerElements(
                            "build", "plugins");
                    final NodeGavtcs camelQuarkusPluginNode = plugins.childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(gavtcs -> gavtcs.getArtifactId().equals("camel-quarkus-maven-plugin"))
                            .findFirst()
                            .get();

                    /* Replace the org.apache.camel:camel-catalog dependency with org.apache.camel.quarkus:camel-quarkus-catalog */
                    final ContainerElement deps = camelQuarkusPluginNode.getNode()
                            .getOrAddChildContainerElement("dependencies");
                    final ContainerElement camelCatalogDependency = deps.childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(gavtcs -> "org.apache.camel".equals(gavtcs.getGroupId())
                                    && "camel-catalog".equals(gavtcs.getArtifactId()))
                            .findFirst()
                            .map(NodeGavtcs::getNode)
                            .orElseGet(() -> deps.addChildContainerElement("dependency"));
                    camelCatalogDependency.addOrSetChildTextElement("groupId", "org.apache.camel.quarkus");
                    camelCatalogDependency.addOrSetChildTextElement("artifactId", "camel-quarkus-catalog");
                    camelCatalogDependency.addOrSetChildTextElement("version", "${camel-quarkus-community.version}");

                    /* Set extendClassPathCatalog to true */
                    ContainerElement config = camelQuarkusPluginNode.getNode()
                            .getChildContainerElement("executions", "execution", "configuration").get();
                    config.addOrSetChildTextElement("extendClassPathCatalog", "true");
                }).transform(basedir.toPath().resolve("catalog/pom.xml"));

        /* Edit poms/bom/pom.xml */
        PomTransformer.builder().charset(charset).transformers(
                (TransformationContext context) -> {

                    final ContainerElement dependencyManagementDeps = context.getOrAddContainerElements(
                            "dependencyManagement",
                            "dependencies");
                    /* Add camel-sap and camel-quarkus-sap dependencies */
                    dependencyManagementDeps.addGavtcs(new Gavtcs("org.fusesource", "camel-sap", "${camel-fusesource.version}",
                            Type.empty(), "", "", Ga.of("org.eclipse:osgi").toGaPattern()));
                    dependencyManagementDeps
                            .addGavtcs(new Gavtcs("org.apache.camel.quarkus", "camel-quarkus-sap", "${camel-quarkus.version}"));
                    dependencyManagementDeps.addGavtcs(
                            new Gavtcs("org.apache.camel.quarkus", "camel-quarkus-sap-deployment", "${camel-quarkus.version}"));

                    /** Add camel-cics, camel-quarkus-cics and ctgClient dependencies */
                    dependencyManagementDeps.addGavtcs(new Gavtcs("org.fusesource", "camel-cics", "${camel-fusesource.version}",
                            Type.empty(), null, null, Ga.of("org.eclipse:osgi").toGaPattern()));
                    dependencyManagementDeps
                            .addGavtcs(
                                    new Gavtcs("org.apache.camel.quarkus", "camel-quarkus-cics", "${camel-quarkus.version}"));
                    dependencyManagementDeps.addGavtcs(
                            new Gavtcs("org.apache.camel.quarkus", "camel-quarkus-cics-deployment",
                                    "${camel-quarkus.version}"));
                    dependencyManagementDeps.addGavtcs(
                            new Gavtcs("com.ibm", "ctgclient", "${ctgClient.version}"));

                    /* Add quarkus-artemis-bom */
                    Gavtcs qpidBom = new Gavtcs("org.amqphub.quarkus", "quarkus-qpid-jms-bom", "${quarkus-qpid-jms.version}",
                            Type.pom(), null, "import");
                    final NodeGavtcs qpidBomNode = dependencyManagementDeps.childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(gavtcs -> gavtcs.equals(qpidBom))
                            .findFirst()
                            .get();
                    dependencyManagementDeps.addGavtcs(
                            new Gavtcs("io.quarkiverse.artemis", "quarkus-artemis-bom", "${quarkiverse-artemis.version}",
                                    Type.pom(),
                                    null, "import"),
                            qpidBomNode.getNode().previousSiblingInsertionRefNode());

                    /* Add camel-kamelets dependency */
                    dependencyManagementDeps
                            .addGavtcs(new Gavtcs("org.apache.camel.kamelets", "camel-kamelets", "${camel-kamelets.version}"));

                    /* Add tools.profiler:async-profiler dependency */
                    dependencyManagementDeps
                            .addGavtcs(new Gavtcs("tools.profiler", "async-profiler", "${async-profiler.version}"));

                    /* Add io.quarkuiverse.artemis.* in resolutionEntryPointInclude */
                    final ContainerElement plugins = context.getOrAddContainerElements(
                            "build", "plugins");
                    final NodeGavtcs cqPluginNode = plugins.childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(gavtcs -> gavtcs.getArtifactId().equals("cq-maven-plugin"))
                            .findFirst()
                            .get();
                    ContainerElement config = cqPluginNode.getNode()
                            .getChildContainerElement("executions", "execution", "configuration",
                                    "resolutionEntryPointIncludes")
                            .get();
                    config.addChildTextElementIfNeeded("resolutionEntryPointInclude", "io.quarkiverse.artemis:*",
                            Comparator.comparing(Map.Entry::getValue, Comparators.before("io.quarkiverse.cxf:*")));
                    config.addChildTextElementIfNeeded("resolutionEntryPointInclude", "org.apache.camel.kamelets:*",
                            Comparator.comparing(Map.Entry::getValue, Comparators.after("org.apache.camel.quarkus:*")));

                    /* Change quarkus-enforcer-rules to use the community */
                    final String quarkusCommunityVersion = "${quarkus-community.version}";
                    ContainerElement quarkusEnforcerRulesDep = cqPluginNode.getNode()
                            .getChildContainerElement("dependencies", "dependency")
                            .get();
                    quarkusEnforcerRulesDep.asGavtcsElement().setVersion(quarkusCommunityVersion);

                }).transform(basedir.toPath().resolve("poms/bom/pom.xml"));

        /* Edit poms/bom-test/pom.xml */
        PomTransformer.builder().charset(charset).transformers(
                (TransformationContext context) -> {

                    /*
                     * Change the version of io.quarkiverse.cxf:quarkus-cxf-bom-test from ${quarkiverse-cxf.version} to
                     * ${quarkiverse-cxf-community.version}
                     */
                    Gavtcs qcxfBom = new Gavtcs("io.quarkiverse.cxf", "quarkus-cxf-bom-test", "${quarkiverse-cxf.version}",
                            Type.pom(), null, "import");
                    final ContainerElement dependencyManagementDeps = context.getOrAddContainerElements(
                            "dependencyManagement",
                            "dependencies");
                    final NodeGavtcs qcxfBomNode = dependencyManagementDeps.childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(gavtcs -> gavtcs.equals(qcxfBom))
                            .findFirst()
                            .get();
                    qcxfBomNode.getNode().asGavtcsElement().setVersion("${quarkiverse-cxf-community.version}");

                    /* Remove quarkus-artemis-bom */
                    GavtcsPattern artemisBom = GavtcsPattern.of("io.quarkiverse.artemis:quarkus-artemis-bom");
                    dependencyManagementDeps.childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(gavtcs -> artemisBom.matches(gavtcs))
                            .findFirst()
                            .ifPresent(dep -> dep.getNode().remove(Siblings.previous(Siblings.commentsOrWhitespace())));
                }).transform(basedir.toPath().resolve("poms/bom-test/pom.xml"));

        /* Edit extensions-jvm/pom.xml to add cics & sap extension */
        PomTransformer.builder().charset(charset).transformers(
                (TransformationContext context) -> {
                    final ContainerElement profileParent = context.getOrAddProfileParent(null);
                    final ContainerElement modules = profileParent.getOrAddChildContainerElement("modules");

                    modules.addChildTextElement("module", "cics");
                    modules.addChildTextElement("module", "sap");
                }).transform(basedir.toPath().resolve("extensions-jvm/pom.xml"));

        /* Edit integration-tests-jvm/pom.xml to add cics & sap test */
        PomTransformer.builder().charset(charset).transformers(
                (TransformationContext context) -> {
                    final ContainerElement profileParent = context.getOrAddProfileParent(null);
                    final ContainerElement modules = profileParent.getOrAddChildContainerElement("modules");

                    modules.addChildTextElement("module", "cics");
                    modules.addChildTextElement("module", "sap");
                }).transform(basedir.toPath().resolve("integration-tests-jvm/pom.xml"));

        /*
         * Edit extensions-core/core/runtime/pom.xml to use the community version for the
         * camel-quarkus-diagram conditional dev mode dependency, as it is a community-only extension
         */
        PomTransformer.builder().charset(charset).transformers(
                (TransformationContext context) -> {
                    final ContainerElement plugins = context.getOrAddContainerElements("build", "plugins");
                    final ContainerElement quarkusExtensionPlugin = plugins.childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(gavtcs -> "io.quarkus".equals(gavtcs.getGroupId())
                                    && "quarkus-extension-maven-plugin".equals(gavtcs.getArtifactId()))
                            .findFirst()
                            .orElseThrow()
                            .getNode();
                    final ContainerElement conditionalDevDependencies = quarkusExtensionPlugin
                            .getChildContainerElement("configuration", "conditionalDevDependencies")
                            .orElseThrow(() -> new IllegalStateException(
                                    "Could not find <conditionalDevDependencies> in the configuration of"
                                            + " io.quarkus:quarkus-extension-maven-plugin in"
                                            + " extensions-core/core/runtime/pom.xml"));
                    final String communityVersion = "${camel-quarkus-community.version}";
                    conditionalDevDependencies.childTextElementsStream()
                            .filter(artifact -> artifact.getTextContent()
                                    .startsWith("org.apache.camel.quarkus:camel-quarkus-diagram:"))
                            .forEach(artifact -> {
                                final String newValue = "org.apache.camel.quarkus:camel-quarkus-diagram:"
                                        + communityVersion;
                                getLog().info("Setting in extensions-core/core/runtime/pom.xml: "
                                        + artifact.getTextContent() + " -> " + newValue);
                                artifact.setTextContent(newValue);
                            });
                }).transform(basedir.toPath().resolve("extensions-core/core/runtime/pom.xml"));

        // Force Camel community version for unsupported Maven plugins
        final Path buildParentItPomPath = basedir.toPath().resolve("poms/build-parent-it/pom.xml");
        PomTransformer.builder().charset(charset).transformers(
                (TransformationContext context) -> {
                    final ContainerElement managedPlugins = context.getOrAddContainerElements("build", "pluginManagement",
                            "plugins");
                    managedPlugins.childElementsStream()
                            .map(ContainerElement::asGavtcs)
                            .filter(gavtcs -> "camel-salesforce-maven-plugin".equals(gavtcs.getArtifactId())
                                    || "camel-servicenow-maven-plugin".equals(gavtcs.getArtifactId()))
                            .peek(gavtcs -> getLog()
                                    .info("Updating " + gavtcs.getArtifactId() + " version to ${camel-community-version}"))
                            .map(PomTransformer.NodeGavtcs::getNode)
                            .forEach(containerElement -> containerElement.asGavtcsElement()
                                    .setVersion("${camel-community-version}"));
                }).transform(buildParentItPomPath);

        /* Develocity is a community-only concern - get rid of it */
        removeDevelocity();

        /*
         * Copy certain files from the older product branch
         */
        final List<String> filesToCopy = Arrays.asList("Jenkinsfile.redhat",
                "product/jenkinsfile-stage-template.txt",
                "product/pom.xml",
                "product/README.adoc",
                "product/settings.xml",
                "product/camel-quarkus-testing.sh",
                "product/src/main/resources/quarkus-cxf-product-source.json",
                "product/src/main/resources/camel-quarkus-product-source.json",
                "extensions-jvm/sap/",
                "integration-tests-jvm/sap/",
                "extensions-jvm/cics/",
                "integration-tests-jvm/cics/");

        try (Repository repo = new FileRepositoryBuilder()
                .readEnvironment() // scan environment GIT_* variables
                .setWorkTree(basedir)
                .build()) {

            final ObjectId fromBranchId = repo.resolve(fromBranch);

            try (RevWalk revWalk = new RevWalk(repo, Integer.MAX_VALUE)) {
                final RevCommit commit = revWalk.parseCommit(fromBranchId);
                // and using commit's tree find the path
                final RevTree tree = commit.getTree();

                for (String relPath : filesToCopy) {
                    try (TreeWalk treeWalk = new TreeWalk(repo)) {
                        treeWalk.addTree(tree);
                        treeWalk.setRecursive(true);
                        treeWalk.setFilter(PathFilter.create(relPath));
                        boolean found = false;
                        while (treeWalk.next()) {
                            final ObjectId objectId = treeWalk.getObjectId(0);

                            final String copyPath = treeWalk.getPathString();
                            final Path destFile = basedir.toPath().resolve(copyPath);

                            getLog().info("Copying from " + fromBranch + ": " + copyPath);
                            Files.createDirectories(destFile.getParent());
                            try (OutputStream out = Files.newOutputStream(destFile)) {
                                repo.open(objectId).copyTo(out);
                            }
                            found = true;
                        }
                        if (!found) {
                            throw new IllegalStateException("Could not find '" + relPath + "' in branch " + fromBranch);
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new RuntimeException("Could not copy files from " + fromBranch + " to the work tree", e);
        }

        /* Adjust the version in product/pom.xml */
        final String newVersion = version + RHBAC_SNAPSHOT_SUFFIX;
        getLog().info("Setting version to " + newVersion + " in product/pom.xml");
        getLog().info("Removing <modules>...</modules> from product/pom.xml");
        PomTransformer.builder().charset(charset).transformers(
                Parent.setVersion(newVersion),
                Modules.removeAll())
                .transform(basedir.toPath().resolve("product/pom.xml"));
    }

    /**
     * Removes the <a href="https://develocity.apache.org">Develocity</a> build scan setup from the source tree:
     * all {@code com.gradle} extensions are removed from {@code .mvn/extensions.xml} and {@code .mvn/develocity.xml}
     * is deleted. Develocity is an upstream-only service that the product branches must not talk to.
     * <p>
     * Both steps are no-ops if the respective files do not exist, so that this keeps working when the upstream
     * removes Develocity on its own.
     */
    void removeDevelocity() {
        final Path mvnDir = basedir.toPath().resolve(".mvn");

        /* Remove the Develocity extensions from .mvn/extensions.xml */
        final Path extensionsXmlPath = mvnDir.resolve("extensions.xml");
        if (Files.isRegularFile(extensionsXmlPath)) {
            final Editor editor = new Editor(Document.of(extensionsXmlPath));
            final List<Element> develocityExtensions = editor.root()
                    .childElements("extension")
                    .filter(extension -> extension.childElement("groupId")
                            .map(Element::textContentTrimmed)
                            .filter(DEVELOCITY_GROUP_ID::equals)
                            .isPresent())
                    .collect(Collectors.toList());
            if (!develocityExtensions.isEmpty()) {
                develocityExtensions.forEach(extension -> {
                    getLog().info("Removing from .mvn/extensions.xml: " + DEVELOCITY_GROUP_ID + ":"
                            + extension.childElement("artifactId").map(Element::textContentTrimmed).orElse("?"));
                    editor.removeElement(extension);
                });
                try {
                    Files.writeString(extensionsXmlPath, editor.toXml(), charset);
                } catch (IOException e) {
                    throw new RuntimeException("Could not write " + extensionsXmlPath, e);
                }
            }
        }

        /* Remove .mvn/develocity.xml */
        final Path develocityXmlPath = mvnDir.resolve("develocity.xml");
        try {
            if (Files.deleteIfExists(develocityXmlPath)) {
                getLog().info("Removing .mvn/develocity.xml");
            }
        } catch (IOException e) {
            throw new RuntimeException("Could not delete " + develocityXmlPath, e);
        }
    }

    static void addProperty(
            final ContainerElement props,
            final String artifactId,
            final String initialVersion,
            final String trailingComment,
            final Comparator<String> where,
            Consumer<String> log) {

        log.accept("Adding to pom.xml: " + artifactId + ".version property " + initialVersion);
        final TextElement textElement = props.addChildTextElementIfNeeded(artifactId + ".version", initialVersion,
                Comparator.comparing(Map.Entry::getKey, where));
        if (trailingComment != null) {
            final Element n = textElement.getNode();
            final Comment cmt = new Comment(trailingComment);
            n.parent().insertChildBefore(n.nextSibling().orElse(null), cmt);
        }
    }

}
