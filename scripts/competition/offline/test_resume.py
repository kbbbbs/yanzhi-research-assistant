"""Mock checks only. No real Docker, JVM or frontend invoked."""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import resume

PIPE = "npipe:////./pipe/dockerDesktopLinuxEngine"
IMAGE = "sha256:" + "a"*64


class ResumeTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.argv = ["--work", str(self.root), "--image", IMAGE]
        self.answer = [PIPE, "linux", json.dumps([{"Os":"linux","Id":IMAGE}])]

    def test_permission_denied_does_not_stage_or_create(self):
        denied = subprocess.CalledProcessError(1, "docker", stderr="permission denied")
        with patch.object(resume.launch, "docker", side_effect=[PIPE, denied]) as docker, \
             patch.object(resume.stage, "prepare") as prepare:
            self.assertEqual("ENGINE_ACCESS_DENIED", resume.run(self.argv))
            self.assertEqual(2, docker.call_count)
            prepare.assert_not_called()
            self.assertEqual([], list(self.root.iterdir()))

    def test_never_pull_select_tags_or_use_remote_context(self):
        for answer, code in ((["tcp://invalid"], "LOCAL_CONTEXT_REQUIRED"),
                             ([PIPE, "windows"], "LINUX_ENGINE_REQUIRED"),
                             ([PIPE, "linux", subprocess.CalledProcessError(1,"docker",stderr="No such image")],
                              "IMAGE_NOT_CACHED"),
                             ([PIPE,"linux",'[{"Id":"other","Os":"linux"}]'], "IMAGE_MISMATCH")):
            with patch.object(resume.launch, "docker", side_effect=answer) as docker:
                self.assertEqual(code, resume.run(self.argv))
                for call in docker.call_args_list:
                    self.assertIn(call.args[0], ("context", "version", "image"))
        with patch.object(resume.launch, "docker") as docker:
            self.assertEqual("IMMUTABLE_ID_REQUIRED", resume.run(["--image", "repo:latest"]))
            docker.assert_not_called()

    def test_check_only_requires_no_output_or_paper_copy(self):
        with patch.object(resume.launch, "docker", side_effect=self.answer), \
             patch.object(resume, "check_inputs") as pre, patch.object(resume.stage,"prepare") as freeze, \
             patch.object(resume.launch, "main") as start:
            self.assertEqual("PREFLIGHT_ONLY", resume.run(self.argv+["--check"]))
            pre.assert_called_once()
            freeze.assert_not_called()
            start.assert_not_called()
            self.assertEqual([],list(self.root.iterdir()))

    def test_cached_list_filters_out_tags_and_never_auto_selects_images(self):
        with patch.object(resume.launch, "docker", side_effect=[PIPE,"linux",IMAGE+"\n"+IMAGE+"\nnoise"]), \
             patch.object(resume.stage, "prepare") as freeze, patch("builtins.print") as show:
            self.assertEqual("SELECT_LOCAL_IMAGE",resume.run(["--check"]))
            show.assert_called_once_with(IMAGE)
            freeze.assert_not_called()

    def test_incomplete_local_cache_cannot_reach_stage(self):
        with patch.object(resume.launch,"docker",side_effect=self.answer), \
             patch.object(resume.stage,"prepare") as freeze:
            self.assertEqual("INPUTS_INCOMPLETE", resume.run(self.argv))
            freeze.assert_not_called()

    def test_success_path_keeps_full_scope_and_uses_unique_outputs(self):
        with patch.object(resume.launch,"docker",side_effect=self.answer*2), \
             patch.object(resume,"check_inputs"), patch.object(resume.stage,"prepare") as freeze, \
             patch.object(resume.launch,"main") as start:
            for _ in range(2):
                self.assertEqual("VERIFIED",resume.run(self.argv))
                self.assertIsNone(freeze.call_args.args[4])
                self.assertIs(freeze.call_args.kwargs["with_ui"],True)
                args = start.call_args.args[0]
                self.assertIn("--with-ui",args)
                self.assertEqual(IMAGE, args[args.index("--image")+1])
            self.assertNotEqual(*[call.args[2] for call in freeze.call_args_list])
